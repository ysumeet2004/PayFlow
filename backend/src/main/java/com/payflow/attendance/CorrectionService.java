package com.payflow.attendance;

import com.payflow.attendance.AttendanceService.RecordView;
import com.payflow.attendance.WorkCalendar.Day;
import com.payflow.attendance.WorkCalendar.EmployeeFacts;
import com.payflow.audit.AuditService;
import com.payflow.shared.api.Versions;
import com.payflow.shared.event.Notify;
import com.payflow.shared.error.ApiException;
import com.payflow.shared.security.AuthPrincipal;
import com.payflow.shared.time.PeriodGuard;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
public class CorrectionService {

    public record CorrectionRequest(
            @NotNull LocalDate workDate,
            @NotNull @Pattern(regexp = "PRESENT|ABSENT|HALF_DAY") String requestedStatus,
            OffsetDateTime clockInAt,
            OffsetDateTime clockOutAt,
            @NotBlank @Size(min = 5, max = 500) String reason) {
    }

    public record DecisionRequest(@Size(max = 500) String comment, @NotNull Long version) {
    }

    public record CorrectionView(UUID id, UUID employeeId, String employeeName, LocalDate workDate, String requestedStatus,
            OffsetDateTime requestedClockInAt, OffsetDateTime requestedClockOutAt, String reason, String status,
            Map<String, Object> originalValues, UUID approverEmployeeId, String approverName, String decisionComment,
            OffsetDateTime decidedAt, OffsetDateTime createdAt, String timezone, long version) {
    }

    private static final String SELECT = """
            select c.*, e.first_name || ' ' || e.last_name as employee_name, a.first_name || ' ' || a.last_name as approver_name,
                coalesce((select s.timezone from payflow.employee_schedule_assignments x
                    join payflow.work_schedules s on s.company_id = x.company_id and s.id = x.schedule_id
                    where x.company_id = c.company_id and x.employee_id = c.employee_id and x.effective_from <= c.work_date
                        and (x.effective_to is null or x.effective_to >= c.work_date) limit 1),
                (select d.timezone from payflow.work_schedules d where d.company_id = c.company_id and d.is_default limit 1)) as schedule_zone
            from payflow.attendance_corrections c
            join payflow.employees e on e.company_id = c.company_id and e.id = c.employee_id
            left join payflow.employees a on a.company_id = c.company_id and a.id = c.approver_employee_id
            """;

    private final JdbcClient jdbc;
    private final WorkCalendar calendar;
    private final AttendanceService attendance;
    private final PeriodGuard periods;
    private final AuditService audit;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final JsonMapper json;

    public CorrectionService(JdbcClient jdbc, WorkCalendar calendar, AttendanceService attendance, PeriodGuard periods, AuditService audit,
            JsonMapper json, org.springframework.context.ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.calendar = calendar;
        this.attendance = attendance;
        this.periods = periods;
        this.audit = audit;
        this.events = events;
        this.json = json;
    }

    @Transactional
    public CorrectionView submit(AuthPrincipal principal, UUID employeeId, CorrectionRequest r) {
        UUID companyId = principal.companyId();
        EmployeeFacts emp = calendar.employee(companyId, employeeId);
        Day day = calendar.day(companyId, employeeId, r.workDate());
        if (!day.employed()) {
            throw ApiException.validation("workDate", "is outside your employment dates");
        }
        if (r.workDate().isAfter(calendar.today(companyId, employeeId))) {
            throw ApiException.validation("workDate", "cannot be in the future");
        }
        AttendanceService.validateClocks(r.requestedStatus(), r.clockInAt(), r.clockOutAt(), r.workDate(), day);
        periods.assertOpen(companyId, r.workDate());
        Optional<RecordView> existing = attendance.find(companyId, employeeId, r.workDate());
        if (existing.isPresent() && "LEAVE".equals(existing.get().source())) {
            throw ApiException.conflict("LEAVE_RECORD", "This day comes from approved leave; cancel the leave instead");
        }
        UUID approver = activeManager(companyId, emp.reportingManagerId());
        UUID id = jdbc.sql("""
                insert into payflow.attendance_corrections (company_id, employee_id, work_date, attendance_id, original_values,
                    requested_status, requested_clock_in_at, requested_clock_out_at, reason, approver_employee_id, created_by)
                values (:c, :e, :d, :a, cast(:orig as jsonb), :s, :in, :out, :reason, :approver, :u) returning id
                """).param("c", companyId).param("e", employeeId).param("d", r.workDate())
                .param("a", existing.map(RecordView::id).orElse(null))
                .param("orig", existing.map(x -> json.writeValueAsString(AttendanceService.snapshot(x))).orElse(null))
                .param("s", r.requestedStatus()).param("in", r.clockInAt()).param("out", r.clockOutAt()).param("reason", r.reason().trim())
                .param("approver", approver).param("u", principal.userId()).query(UUID.class).single();
        audit.record("ATTENDANCE_CORRECTION_REQUESTED", "ATTENDANCE_CORRECTION", id, null, Map.of("workDate", r.workDate().toString()));
        return get(companyId, id);
    }

    @Transactional(readOnly = true)
    public List<CorrectionView> mine(UUID companyId, UUID employeeId) {
        return jdbc.sql(SELECT + " where c.company_id = :c and c.employee_id = :e order by c.created_at desc limit 200")
                .param("c", companyId).param("e", employeeId).query(this::map).list();
    }

    @Transactional(readOnly = true)
    public List<CorrectionView> inbox(AuthPrincipal principal, String status) {
        boolean hr = principal.has("attendance:manage");
        return jdbc.sql(SELECT + """
                 where c.company_id = :c and (cast(:s as text) is null or c.status = :s)
                   and ((cast(:me as uuid) is not null and c.approver_employee_id = :me) or (:hr and c.approver_employee_id is null))
                   and (cast(:me as uuid) is null or c.employee_id <> :me)
                 order by c.created_at desc limit 500
                """).param("c", principal.companyId()).param("s", status).param("me", principal.employeeId()).param("hr", hr)
                .query(this::map).list();
    }

    @Transactional
    public CorrectionView cancel(UUID companyId, UUID employeeId, UUID id, long version) {
        CorrectionView current = get(companyId, id);
        if (!current.employeeId().equals(employeeId)) {
            throw ApiException.notFound("Correction request");
        }
        int rows = jdbc.sql("""
                update payflow.attendance_corrections set status = 'CANCELLED', version = version + 1
                where company_id = :c and id = :id and status = 'PENDING' and version = :v
                """).param("c", companyId).param("id", id).param("v", version).update();
        if (rows != 1) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only your pending requests can be cancelled; reload and try again");
        }
        audit.record("ATTENDANCE_CORRECTION_CANCELLED", "ATTENDANCE_CORRECTION", id);
        return get(companyId, id);
    }

    @Transactional
    public CorrectionView decide(AuthPrincipal principal, UUID id, boolean approve, DecisionRequest r) {
        UUID companyId = principal.companyId();
        CorrectionView current = jdbc.sql(SELECT + " where c.company_id = :c and c.id = :id for update of c").param("c", companyId).param("id", id)
                .query(this::map).optional().orElseThrow(() -> ApiException.notFound("Correction request"));
        if (current.employeeId().equals(principal.employeeId())) {
            throw ApiException.forbidden("SELF_APPROVAL", "Your own requests are decided by your manager or HR");
        }
        UUID approver = activeManager(companyId, calendar.employee(companyId, current.employeeId()).reportingManagerId());
        boolean allowed = approver != null ? approver.equals(principal.employeeId()) : principal.has("attendance:manage");
        if (!allowed) {
            throw ApiException.notFound("Correction request");
        }
        if (!"PENDING".equals(current.status())) {
            throw ApiException.conflict("INVALID_TRANSITION", "This request was already " + current.status().toLowerCase());
        }
        if (current.version() != Versions.require(r.version())) {
            throw ApiException.conflict("STALE_UPDATE", "The request changed; reload and try again");
        }
        String comment = r.comment() == null || r.comment().isBlank() ? null : r.comment().trim();
        if (!approve && comment == null) {
            throw ApiException.validation("comment", "is required when rejecting");
        }
        UUID attendanceId = null;
        String originalAtDecision = attendance.find(companyId, current.employeeId(), current.workDate())
                .map(x -> json.writeValueAsString(AttendanceService.snapshot(x))).orElse(null);
        if (approve) {
            RecordView applied = attendance.write(companyId, principal.userId(), current.employeeId(), current.workDate(),
                    current.requestedStatus(), current.requestedClockInAt(), current.requestedClockOutAt(), "Correction: " + current.reason(),
                    "CORRECTION", null);
            attendanceId = applied.id();
        }
        jdbc.sql("""
                update payflow.attendance_corrections set status = :s, decided_by = :u, decided_at = now(), decision_comment = :comment,
                    approver_employee_id = :approver, attendance_id = coalesce(:a, attendance_id),
                    original_values = cast(:orig as jsonb), version = version + 1
                where company_id = :c and id = :id
                """).param("orig", originalAtDecision).param("s", approve ? "APPROVED" : "REJECTED").param("u", principal.userId()).param("comment", comment)
                .param("approver", approver).param("a", attendanceId).param("c", companyId).param("id", id).update();
        audit.record(approve ? "ATTENDANCE_CORRECTION_APPROVED" : "ATTENDANCE_CORRECTION_REJECTED", "ATTENDANCE_CORRECTION", id, null,
                Map.of("workDate", current.workDate().toString()));
        events.publishEvent(Notify.employee(principal.companyId(), current.employeeId(), approve ? "CORRECTION_APPROVED" : "CORRECTION_REJECTED",
                approve ? "Attendance correction approved" : "Attendance correction declined",
                "Your correction for " + current.workDate() + (approve ? " was approved." : " was declined."), "ATTENDANCE_CORRECTION", id));
        return get(companyId, id);
    }

    @Transactional(readOnly = true)
    public CorrectionView get(UUID companyId, UUID id) {
        return jdbc.sql(SELECT + " where c.company_id = :c and c.id = :id").param("c", companyId).param("id", id)
                .query(this::map).optional().orElseThrow(() -> ApiException.notFound("Correction request"));
    }

    private UUID activeManager(UUID companyId, UUID managerId) {
        if (managerId == null) {
            return null;
        }
        String status = calendar.employee(companyId, managerId).status();
        return AttendanceService.WORKING_STATUSES.contains(status) || "ON_LEAVE".equals(status) ? managerId : null;
    }

    @SuppressWarnings("unchecked")
    private CorrectionView map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        String original = rs.getString("original_values");
        return new CorrectionView(rs.getObject("id", UUID.class), rs.getObject("employee_id", UUID.class), rs.getString("employee_name"),
                rs.getObject("work_date", LocalDate.class), rs.getString("requested_status"),
                rs.getObject("requested_clock_in_at", OffsetDateTime.class), rs.getObject("requested_clock_out_at", OffsetDateTime.class),
                rs.getString("reason"), rs.getString("status"), original == null ? null : json.readValue(original, Map.class),
                rs.getObject("approver_employee_id", UUID.class), rs.getString("approver_name"), rs.getString("decision_comment"),
                rs.getObject("decided_at", OffsetDateTime.class), rs.getObject("created_at", OffsetDateTime.class),
                rs.getString("schedule_zone"), rs.getLong("version"));
    }
}
