package com.payflow.leave;

import com.payflow.attendance.WorkCalendar;
import com.payflow.attendance.WorkCalendar.Day;
import com.payflow.attendance.WorkCalendar.EmployeeFacts;
import com.payflow.audit.AuditService;
import com.payflow.leave.LeaveLedger.Balance;
import com.payflow.leave.LeavePolicyService.Policy;
import com.payflow.shared.api.Versions;
import com.payflow.shared.event.Notify;
import com.payflow.shared.error.ApiException;
import com.payflow.shared.security.AuthPrincipal;
import com.payflow.shared.time.CompanyClock;
import com.payflow.shared.time.PeriodGuard;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LeaveRequestService {

    public record LeaveRequest(
            @NotNull UUID leaveTypeId,
            @NotNull LocalDate startDate,
            @NotNull LocalDate endDate,
            @Pattern(regexp = "FULL_DAY|HALF_DAY_FIRST|HALF_DAY_SECOND") String duration,
            @NotBlank @Size(min = 3, max = 500) String reason) {
    }

    public record DecisionRequest(@Size(max = 500) String comment, @NotNull Long version) {
    }

    public record CancelRequest(@Size(max = 500) String reason, @NotNull Long version) {
    }

    public record Quote(BigDecimal days, List<LocalDate> leaveDates, Balance balance, BigDecimal balanceAfter, boolean allowed,
            List<String> problems) {
    }

    public record RequestView(UUID id, UUID employeeId, String employeeName, UUID leaveTypeId, String leaveTypeCode, String leaveTypeName,
            String color, LocalDate startDate, LocalDate endDate, String duration, BigDecimal days, String reason, String status,
            UUID approverEmployeeId, String approverName, String decisionComment, OffsetDateTime decidedAt, String cancelReason,
            OffsetDateTime cancelledAt, OffsetDateTime createdAt, long version) {
    }

    private static final Set<String> CAN_REQUEST = Set.of("ACTIVE", "NOTICE_PERIOD", "ON_LEAVE");
    private static final String SELECT = """
            select r.*, e.first_name || ' ' || e.last_name as employee_name, t.code as type_code, t.name as type_name, t.color,
                   a.first_name || ' ' || a.last_name as approver_name
            from payflow.leave_requests r
            join payflow.employees e on e.company_id = r.company_id and e.id = r.employee_id
            join payflow.leave_types t on t.company_id = r.company_id and t.id = r.leave_type_id
            left join payflow.employees a on a.company_id = r.company_id and a.id = r.approver_employee_id
            """;

    private final JdbcClient jdbc;
    private final WorkCalendar calendar;
    private final LeavePolicyService policies;
    private final LeaveLedger ledger;
    private final PeriodGuard periods;
    private final CompanyClock clock;
    private final AuditService audit;
    private final org.springframework.context.ApplicationEventPublisher events;

    public LeaveRequestService(JdbcClient jdbc, WorkCalendar calendar, LeavePolicyService policies, LeaveLedger ledger, PeriodGuard periods,
            CompanyClock clock, AuditService audit, org.springframework.context.ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.calendar = calendar;
        this.policies = policies;
        this.ledger = ledger;
        this.periods = periods;
        this.clock = clock;
        this.audit = audit;
        this.events = events;
    }

    @Transactional
    public List<Balance> balances(UUID companyId, UUID employeeId, Integer year) {
        LocalDate today = clock.today(companyId);
        EmployeeFacts emp = calendar.employee(companyId, employeeId);
        return ledger.balances(companyId, employeeId, emp.hireDate(), year == null ? today.getYear() : year, today);
    }

    @Transactional
    public List<LeaveLedger.Entry> entries(UUID companyId, UUID employeeId, Integer year) {
        LocalDate today = clock.today(companyId);
        balances(companyId, employeeId, year);
        return ledger.entries(companyId, employeeId, year == null ? today.getYear() : year);
    }

    @Transactional
    public Balance adjust(AuthPrincipal principal, UUID employeeId, UUID typeId, int year, BigDecimal days, String reason) {
        if (employeeId.equals(principal.employeeId())) {
            throw ApiException.forbidden("SELF_ACTION_FORBIDDEN", "Your own balance must be adjusted by someone else");
        }
        lockEmployee(principal.companyId(), employeeId);
        LocalDate today = clock.today(principal.companyId());
        if (year > today.getYear() || year < today.getYear() - 1) {
            throw ApiException.validation("year", "must be this year or last year");
        }
        EmployeeFacts emp = calendar.employee(principal.companyId(), employeeId);
        return ledger.adjust(principal.companyId(), principal.userId(), employeeId, emp.hireDate(), typeId, year, days, reason, today);
    }

    @Transactional
    public Quote quote(UUID companyId, UUID employeeId, LeaveRequest r) {
        LocalDate today = clock.today(companyId);
        EmployeeFacts emp = calendar.employee(companyId, employeeId);
        LeavePolicyService.LeaveType type = policies.type(companyId, r.leaveTypeId(), today);
        String duration = r.duration() == null ? "FULL_DAY" : r.duration();
        List<String> problems = new java.util.ArrayList<>();
        if (r.endDate().isBefore(r.startDate())) {
            throw ApiException.validation("endDate", "must be on or after the start date");
        }
        if (r.startDate().getYear() != r.endDate().getYear()) {
            throw ApiException.validation("endDate", "split leave that crosses into a new year into two requests");
        }
        if (!"FULL_DAY".equals(duration) && !r.startDate().equals(r.endDate())) {
            throw ApiException.validation("duration", "half days are single-day requests");
        }
        if (ChronoUnit.DAYS.between(today, r.startDate()) > 365) {
            throw ApiException.validation("startDate", "cannot be more than a year ahead");
        }
        if (!"ACTIVE".equals(type.status())) {
            problems.add("This leave type is archived");
        }
        if (!"FULL_DAY".equals(duration) && !type.allowHalfDay()) {
            problems.add("This leave type cannot be taken as half days");
        }
        if (!CAN_REQUEST.contains(emp.status())) {
            problems.add("Leave can only be requested while employed");
        }
        Policy policy = policies.policyOn(companyId, type.id(), r.startDate()).orElse(null);
        if (policy == null) {
            problems.add("No active policy covers " + r.startDate());
        }
        List<Day> days = calendar.days(companyId, employeeId, r.startDate(), r.endDate());
        if (days.stream().anyMatch(d -> !d.employed())) {
            problems.add("Some dates are outside your employment");
        }
        List<LocalDate> leaveDates = days.stream().filter(Day::scheduled).map(Day::date).toList();
        BigDecimal count = ("FULL_DAY".equals(duration) ? BigDecimal.valueOf(leaveDates.size()) : new BigDecimal("0.5")).setScale(2, java.math.RoundingMode.HALF_UP);
        if (leaveDates.isEmpty()) {
            problems.add("There are no working days in this range");
        }
        List<LocalDate> recorded = jdbc.sql("""
                select work_date from payflow.attendance_records where company_id = :c and employee_id = :e
                  and work_date between :from and :to and source <> 'LEAVE' and status <> 'ABSENT' order by work_date
                """).param("c", companyId).param("e", employeeId).param("from", r.startDate()).param("to", r.endDate())
                .query(LocalDate.class).list();
        if (!recorded.isEmpty()) {
            problems.add("Attendance is already recorded on " + recorded.get(0) + "; ask for an attendance correction instead");
        }
        if (policy != null) {
            if (emp.hireDate() != null && ChronoUnit.DAYS.between(emp.hireDate(), r.startDate()) < policy.minServiceDays()) {
                problems.add("Available after " + policy.minServiceDays() + " days of service");
            }
            if (policy.maxConsecutiveDays() != null && count.compareTo(BigDecimal.valueOf(policy.maxConsecutiveDays())) > 0) {
                problems.add("At most " + policy.maxConsecutiveDays() + " days at a time");
            }
        }
        periods.lockedPeriod(companyId, r.startDate(), r.endDate()).ifPresent(code -> problems.add("Payroll period " + code + " is locked"));
        boolean overlap = jdbc.sql("""
                select exists (select 1 from payflow.leave_requests where company_id = :c and employee_id = :e
                  and status in ('PENDING', 'APPROVED') and start_date <= :to and end_date >= :from
                  and not (duration <> 'FULL_DAY' and :dur <> 'FULL_DAY' and duration <> :dur))
                """).param("c", companyId).param("e", employeeId).param("from", r.startDate()).param("to", r.endDate()).param("dur", duration)
                .query(Boolean.class).single();
        if (overlap) {
            problems.add("You already have leave on these dates");
        }
        Balance balance = ledger.balance(companyId, employeeId, emp.hireDate(), type.id(), r.startDate().getYear(), today);
        BigDecimal after = balance.available().subtract(count);
        if (after.signum() < 0 && (policy == null || !policy.allowNegative())) {
            problems.add("Not enough balance: " + balance.available().toPlainString() + " days available");
        }
        return new Quote(count, leaveDates, balance, after, problems.isEmpty(), problems);
    }

    @Transactional
    public RequestView submit(AuthPrincipal principal, UUID employeeId, LeaveRequest r) {
        UUID companyId = principal.companyId();
        lockEmployee(companyId, employeeId);
        Quote quote = quote(companyId, employeeId, r);
        if (!quote.allowed()) {
            throw ApiException.rule("LEAVE_NOT_ALLOWED", String.join("; ", quote.problems()));
        }
        LocalDate today = clock.today(companyId);
        LeavePolicyService.LeaveType type = policies.type(companyId, r.leaveTypeId(), today);
        Policy policy = policies.policyOn(companyId, type.id(), r.startDate()).orElseThrow();
        EmployeeFacts emp = calendar.employee(companyId, employeeId);
        UUID approver = activeManager(companyId, emp.reportingManagerId());
        UUID id = jdbc.sql("""
                insert into payflow.leave_requests (company_id, employee_id, leave_type_id, policy_version_id, start_date, end_date, duration,
                    days, reason, approver_employee_id, created_by)
                values (:c, :e, :t, :p, :from, :to, :dur, :days, :reason, :approver, :u) returning id
                """).param("c", companyId).param("e", employeeId).param("t", type.id()).param("p", policy.id()).param("from", r.startDate())
                .param("to", r.endDate()).param("dur", r.duration() == null ? "FULL_DAY" : r.duration()).param("days", quote.days())
                .param("reason", r.reason().trim()).param("approver", approver).param("u", principal.userId()).query(UUID.class).single();
        ledger.post(companyId, employeeId, type.id(), r.startDate().getYear(), "RESERVE", quote.days().negate(), id, null, principal.userId());
        audit.record("LEAVE_REQUESTED", "LEAVE_REQUEST", id, null,
                Map.of("leaveType", type.code(), "from", r.startDate().toString(), "to", r.endDate().toString(), "days", quote.days().toPlainString()));
        if (type.requiresApproval() && approver != null) {
            events.publishEvent(Notify.employee(companyId, approver, "LEAVE_REQUESTED", "Leave request to review",
                    emp.fullName() + " asked for " + quote.days().stripTrailingZeros().toPlainString() + " day(s) of " + type.name() + " from "
                            + r.startDate() + " to " + r.endDate() + ".", "LEAVE_REQUEST", id));
        } else if (type.requiresApproval()) {
            events.publishEvent(Notify.permission(companyId, "leave:admin", principal.userId(), "LEAVE_REQUESTED", "Leave request to review",
                    emp.fullName() + " asked for " + type.name() + " from " + r.startDate() + " to " + r.endDate() + ".", "LEAVE_REQUEST", id));
        }
        if (!type.requiresApproval()) {
            RequestView created = get(companyId, id);
            approve(companyId, principal.userId(), created, "Approved automatically");
        }
        return get(companyId, id);
    }

    @Transactional(readOnly = true)
    public List<RequestView> mine(UUID companyId, UUID employeeId) {
        return jdbc.sql(SELECT + " where r.company_id = :c and r.employee_id = :e order by r.start_date desc limit 300")
                .param("c", companyId).param("e", employeeId).query(this::map).list();
    }

    @Transactional(readOnly = true)
    public List<RequestView> search(UUID companyId, UUID employeeId, UUID managerId, LocalDate from, LocalDate to, String status) {
        String team = managerId == null ? "" : """
                 and r.employee_id in (with recursive team as (
                    select id from payflow.employees where company_id = :c and reporting_manager_id = :m
                    union select e2.id from payflow.employees e2 join team t on e2.reporting_manager_id = t.id where e2.company_id = :c)
                  select id from team)""";
        var spec = jdbc.sql(SELECT + " where r.company_id = :c and r.start_date <= :to and r.end_date >= :from"
                + " and (cast(:e as uuid) is null or r.employee_id = :e) and (cast(:s as text) is null or r.status = :s)" + team
                + " order by r.start_date, employee_name limit 1000")
                .param("c", companyId).param("from", from).param("to", to).param("e", employeeId).param("s", status);
        if (managerId != null) {
            spec = spec.param("m", managerId);
        }
        return spec.query(this::map).list();
    }

    @Transactional(readOnly = true)
    public List<RequestView> inbox(AuthPrincipal principal, String status) {
        return jdbc.sql(SELECT + """
                 where r.company_id = :c and (cast(:s as text) is null or r.status = :s)
                   and ((cast(:me as uuid) is not null and r.approver_employee_id = :me) or (:hr and r.approver_employee_id is null))
                   and (cast(:me as uuid) is null or r.employee_id <> :me)
                 order by r.start_date limit 500
                """).param("c", principal.companyId()).param("s", status).param("me", principal.employeeId())
                .param("hr", principal.has("leave:admin")).query(this::map).list();
    }

    @Transactional
    public RequestView decide(AuthPrincipal principal, UUID id, boolean approve, DecisionRequest r) {
        UUID companyId = principal.companyId();
        RequestView current = locked(companyId, id);
        if (current.employeeId().equals(principal.employeeId())) {
            throw ApiException.forbidden("SELF_APPROVAL", "Your own leave is decided by your manager or HR");
        }
        UUID approver = activeManager(companyId, calendar.employee(companyId, current.employeeId()).reportingManagerId());
        boolean allowed = approver != null ? approver.equals(principal.employeeId()) : principal.has("leave:admin");
        if (!allowed) {
            throw ApiException.notFound("Leave request");
        }
        if (!"PENDING".equals(current.status())) {
            throw ApiException.conflict("INVALID_TRANSITION", "This request was already " + current.status().toLowerCase());
        }
        if (current.version() != Versions.require(r.version())) {
            throw ApiException.conflict("STALE_UPDATE", "The request changed; reload and try again");
        }
        String comment = r.comment() == null || r.comment().isBlank() ? null : r.comment().trim();
        if (approve) {
            periods.assertOpen(companyId, current.startDate(), current.endDate());
            jdbc.sql("update payflow.leave_requests set approver_employee_id = :a where company_id = :c and id = :id")
                    .param("a", approver).param("c", companyId).param("id", id).update();
            approve(companyId, principal.userId(), current, comment);
        } else {
            if (comment == null) {
                throw ApiException.validation("comment", "is required when rejecting");
            }
            jdbc.sql("""
                    update payflow.leave_requests set status = 'REJECTED', decided_by = :u, decided_at = now(), decision_comment = :comment,
                        approver_employee_id = :a, version = version + 1
                    where company_id = :c and id = :id
                    """).param("u", principal.userId()).param("comment", comment).param("a", approver).param("c", companyId).param("id", id).update();
            ledger.post(companyId, current.employeeId(), current.leaveTypeId(), current.startDate().getYear(), "RELEASE", current.days(), id,
                    null, principal.userId());
            audit.record("LEAVE_REJECTED", "LEAVE_REQUEST", id, null, Map.of("comment", comment));
            events.publishEvent(Notify.employee(companyId, current.employeeId(), "LEAVE_REJECTED", "Leave request declined",
                    "Your " + current.leaveTypeName() + " request from " + current.startDate() + " to " + current.endDate() + " was declined: " + comment,
                    "LEAVE_REQUEST", id));
        }
        return get(companyId, id);
    }

    @Transactional
    public RequestView cancelOwn(AuthPrincipal principal, UUID employeeId, UUID id, CancelRequest r) {
        RequestView current = locked(principal.companyId(), id);
        if (!current.employeeId().equals(employeeId)) {
            throw ApiException.notFound("Leave request");
        }
        if ("APPROVED".equals(current.status()) && !current.startDate().isAfter(clock.today(principal.companyId()))) {
            throw ApiException.rule("LEAVE_STARTED", "Leave that has started can only be cancelled by HR");
        }
        return cancel(principal, current, r, "LEAVE_CANCELLED");
    }

    @Transactional
    public RequestView adminCancel(AuthPrincipal principal, UUID id, CancelRequest r) {
        RequestView current = locked(principal.companyId(), id);
        if (current.employeeId().equals(principal.employeeId())) {
            throw ApiException.forbidden("SELF_ACTION_FORBIDDEN", "Cancel your own leave from your leave page");
        }
        if (r.reason() == null || r.reason().isBlank()) {
            throw ApiException.validation("reason", "is required");
        }
        return cancel(principal, current, r, "LEAVE_CANCELLED_BY_ADMIN");
    }

    private RequestView cancel(AuthPrincipal principal, RequestView current, CancelRequest r, String action) {
        UUID companyId = principal.companyId();
        if (!Set.of("PENDING", "APPROVED").contains(current.status())) {
            throw ApiException.conflict("INVALID_TRANSITION", "This request was already " + current.status().toLowerCase());
        }
        if (current.version() != Versions.require(r.version())) {
            throw ApiException.conflict("STALE_UPDATE", "The request changed; reload and try again");
        }
        int year = current.startDate().getYear();
        if ("APPROVED".equals(current.status())) {
            periods.assertOpen(companyId, current.startDate(), current.endDate());
            jdbc.sql("""
                    update payflow.attendance_corrections set attendance_id = null
                    where company_id = :c and attendance_id in (select id from payflow.attendance_records where company_id = :c and leave_request_id = :id)
                    """).param("c", companyId).param("id", current.id()).update();
            jdbc.sql("delete from payflow.attendance_records where company_id = :c and leave_request_id = :id")
                    .param("c", companyId).param("id", current.id()).update();
            ledger.post(companyId, current.employeeId(), current.leaveTypeId(), year, "REVERSAL", current.days(), current.id(),
                    "Cancelled", principal.userId());
        } else {
            ledger.post(companyId, current.employeeId(), current.leaveTypeId(), year, "RELEASE", current.days(), current.id(), null,
                    principal.userId());
        }
        jdbc.sql("""
                update payflow.leave_requests set status = 'CANCELLED', cancelled_by = :u, cancelled_at = now(), cancel_reason = :reason,
                    version = version + 1
                where company_id = :c and id = :id
                """).param("u", principal.userId()).param("reason", r.reason() == null || r.reason().isBlank() ? null : r.reason().trim())
                .param("c", companyId).param("id", current.id()).update();
        audit.record(action, "LEAVE_REQUEST", current.id(), null, Map.of("previousStatus", current.status()));
        return get(companyId, current.id());
    }

    private void approve(UUID companyId, UUID actor, RequestView request, String comment) {
        jdbc.sql("""
                update payflow.leave_requests set status = 'APPROVED', decided_by = :u, decided_at = now(), decision_comment = :comment,
                    version = version + 1
                where company_id = :c and id = :id
                """).param("u", actor).param("comment", comment).param("c", companyId).param("id", request.id()).update();
        int year = request.startDate().getYear();
        ledger.post(companyId, request.employeeId(), request.leaveTypeId(), year, "RELEASE", request.days(), request.id(), null, actor);
        ledger.post(companyId, request.employeeId(), request.leaveTypeId(), year, "CONSUME", request.days().negate(), request.id(), null, actor);
        String status = "FULL_DAY".equals(request.duration()) ? "ON_LEAVE" : "HALF_DAY";
        for (Day day : calendar.days(companyId, request.employeeId(), request.startDate(), request.endDate())) {
            if (!day.scheduled()) {
                continue;
            }
            jdbc.sql("""
                    insert into payflow.attendance_records (company_id, employee_id, work_date, status, source, leave_request_id, recorded_by, note)
                    values (:c, :e, :d, :s, 'LEAVE', :r, :u, :note)
                    on conflict (company_id, employee_id, work_date) do update set status = excluded.status, source = 'LEAVE',
                        leave_request_id = excluded.leave_request_id, clock_in_at = null, clock_out_at = null, worked_minutes = 0,
                        overtime_minutes = 0, recorded_by = excluded.recorded_by, note = excluded.note,
                        version = payflow.attendance_records.version + 1
                    """).param("c", companyId).param("e", request.employeeId()).param("d", day.date()).param("s", status)
                    .param("r", request.id()).param("u", actor).param("note", request.leaveTypeName()).update();
        }
        audit.record("LEAVE_APPROVED", "LEAVE_REQUEST", request.id(), null, Map.of("days", request.days().toPlainString()));
        events.publishEvent(Notify.employee(companyId, request.employeeId(), "LEAVE_APPROVED", "Leave approved",
                "Your " + request.leaveTypeName() + " from " + request.startDate() + " to " + request.endDate() + " is approved.", "LEAVE_REQUEST",
                request.id()));
    }

    @Transactional(readOnly = true)
    public RequestView get(UUID companyId, UUID id) {
        return jdbc.sql(SELECT + " where r.company_id = :c and r.id = :id").param("c", companyId).param("id", id)
                .query(this::map).optional().orElseThrow(() -> ApiException.notFound("Leave request"));
    }

    private RequestView locked(UUID companyId, UUID id) {
        return jdbc.sql(SELECT + " where r.company_id = :c and r.id = :id for update of r").param("c", companyId).param("id", id)
                .query(this::map).optional().orElseThrow(() -> ApiException.notFound("Leave request"));
    }

    private void lockEmployee(UUID companyId, UUID employeeId) {
        jdbc.sql("select 1 from payflow.employees where company_id = :c and id = :e for update").param("c", companyId).param("e", employeeId)
                .query(Integer.class).optional().orElseThrow(() -> ApiException.notFound("Employee"));
    }

    private UUID activeManager(UUID companyId, UUID managerId) {
        if (managerId == null) {
            return null;
        }
        String status = calendar.employee(companyId, managerId).status();
        return CAN_REQUEST.contains(status) ? managerId : null;
    }

    private RequestView map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new RequestView(rs.getObject("id", UUID.class), rs.getObject("employee_id", UUID.class), rs.getString("employee_name"),
                rs.getObject("leave_type_id", UUID.class), rs.getString("type_code"), rs.getString("type_name"), rs.getString("color"),
                rs.getObject("start_date", LocalDate.class), rs.getObject("end_date", LocalDate.class), rs.getString("duration"),
                rs.getBigDecimal("days"), rs.getString("reason"), rs.getString("status"), rs.getObject("approver_employee_id", UUID.class),
                rs.getString("approver_name"), rs.getString("decision_comment"), rs.getObject("decided_at", OffsetDateTime.class),
                rs.getString("cancel_reason"), rs.getObject("cancelled_at", OffsetDateTime.class), rs.getObject("created_at", OffsetDateTime.class),
                rs.getLong("version"));
    }
}
