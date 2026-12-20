package com.payflow.attendance;

import com.payflow.attendance.WorkCalendar.Day;
import com.payflow.attendance.WorkCalendar.EmployeeFacts;
import com.payflow.audit.AuditService;
import com.payflow.shared.error.ApiException;
import com.payflow.shared.time.PeriodGuard;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AttendanceService {

    public record RecordView(UUID id, UUID employeeId, String employeeName, LocalDate workDate, String status, OffsetDateTime clockInAt,
            OffsetDateTime clockOutAt, int workedMinutes, int overtimeMinutes, String source, UUID leaveRequestId, String note,
            String timezone, long version) {
    }

    public record DayView(LocalDate date, boolean scheduled, boolean workingDay, String holiday, boolean employed, int expectedMinutes,
            RecordView record) {
    }

    public record MonthView(UUID employeeId, String employeeName, String month, String scheduleName, String timezone, List<DayView> days,
            Map<String, Integer> totals) {
    }

    public record ManualRequest(
            @NotNull UUID employeeId,
            @NotNull LocalDate workDate,
            @NotNull @Pattern(regexp = "PRESENT|ABSENT|HALF_DAY|HOLIDAY|WEEKEND") String status,
            OffsetDateTime clockInAt,
            OffsetDateTime clockOutAt,
            @Size(max = 300) String note,
            Long version) {
    }

    static final Set<String> WORKING_STATUSES = Set.of("ACTIVE", "NOTICE_PERIOD");
    private static final String SELECT = """
            select a.*, e.first_name || ' ' || e.last_name as employee_name,
                coalesce((select s.timezone from payflow.employee_schedule_assignments x
                    join payflow.work_schedules s on s.company_id = x.company_id and s.id = x.schedule_id
                    where x.company_id = a.company_id and x.employee_id = a.employee_id and x.effective_from <= a.work_date
                        and (x.effective_to is null or x.effective_to >= a.work_date) limit 1),
                (select d.timezone from payflow.work_schedules d where d.company_id = a.company_id and d.is_default limit 1)) as schedule_zone
            from payflow.attendance_records a
            join payflow.employees e on e.company_id = a.company_id and e.id = a.employee_id
            """;

    private final JdbcClient jdbc;
    private final WorkCalendar calendar;
    private final PeriodGuard periods;
    private final AuditService audit;

    public AttendanceService(JdbcClient jdbc, WorkCalendar calendar, PeriodGuard periods, AuditService audit) {
        this.jdbc = jdbc;
        this.calendar = calendar;
        this.periods = periods;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<RecordView> list(UUID companyId, UUID employeeId, UUID managerId, LocalDate from, LocalDate to, String status) {
        checkRange(from, to, 62);
        String team = managerId == null ? "" : """
                 and a.employee_id in (with recursive team as (
                    select id from payflow.employees where company_id = :c and reporting_manager_id = :m
                    union select e2.id from payflow.employees e2 join team t on e2.reporting_manager_id = t.id where e2.company_id = :c)
                  select id from team)""";
        var spec = jdbc.sql(SELECT + " where a.company_id = :c and a.work_date between :from and :to"
                + " and (cast(:e as uuid) is null or a.employee_id = :e) and (cast(:s as text) is null or a.status = :s)" + team
                + " order by a.work_date desc, employee_name limit 2000")
                .param("c", companyId).param("from", from).param("to", to).param("e", employeeId).param("s", status);
        if (managerId != null) {
            spec = spec.param("m", managerId);
        }
        return spec.query(this::map).list();
    }

    @Transactional(readOnly = true)
    public MonthView month(UUID companyId, UUID employeeId, java.time.YearMonth month) {
        EmployeeFacts emp = calendar.employee(companyId, employeeId);
        List<Day> days = calendar.days(companyId, employeeId, month.atDay(1), month.atEndOfMonth());
        Map<LocalDate, RecordView> records = new HashMap<>();
        jdbc.sql(SELECT + " where a.company_id = :c and a.employee_id = :e and a.work_date between :from and :to")
                .param("c", companyId).param("e", employeeId).param("from", month.atDay(1)).param("to", month.atEndOfMonth())
                .query(this::map).list().forEach(r -> records.put(r.workDate(), r));
        Map<String, Integer> totals = new LinkedHashMap<>();
        totals.put("scheduledDays", 0);
        totals.put("present", 0);
        totals.put("absent", 0);
        totals.put("halfDay", 0);
        totals.put("onLeave", 0);
        totals.put("unmarked", 0);
        totals.put("workedMinutes", 0);
        totals.put("overtimeMinutes", 0);
        LocalDate today = calendar.today(companyId, employeeId);
        List<DayView> views = days.stream().map(d -> {
            RecordView r = records.get(d.date());
            if (d.scheduled()) {
                totals.merge("scheduledDays", 1, Integer::sum);
                if (r == null && !d.date().isAfter(today)) {
                    totals.merge("unmarked", 1, Integer::sum);
                }
            }
            if (r != null) {
                switch (r.status()) {
                    case "PRESENT" -> totals.merge("present", 1, Integer::sum);
                    case "ABSENT" -> totals.merge("absent", 1, Integer::sum);
                    case "HALF_DAY" -> totals.merge("halfDay", 1, Integer::sum);
                    case "ON_LEAVE" -> totals.merge("onLeave", 1, Integer::sum);
                    default -> {
                    }
                }
                totals.merge("workedMinutes", r.workedMinutes(), Integer::sum);
                totals.merge("overtimeMinutes", r.overtimeMinutes(), Integer::sum);
            }
            return new DayView(d.date(), d.scheduled(), d.workingDay(), d.holiday(), d.employed(), d.schedule().expectedMinutes(), r);
        }).toList();
        return new MonthView(employeeId, emp.fullName(), month.toString(), days.get(0).schedule().name(), days.get(0).schedule().zone().getId(), views, totals);
    }

    @Transactional
    public RecordView checkIn(UUID companyId, UUID actor, UUID employeeId) {
        EmployeeFacts emp = calendar.employee(companyId, employeeId);
        if (!WORKING_STATUSES.contains(emp.status())) {
            throw ApiException.rule("NOT_WORKING", "Check-in is available to active employees only");
        }
        LocalDate today = calendar.today(companyId, employeeId);
        Day day = calendar.day(companyId, employeeId, today);
        if (!day.employed()) {
            throw ApiException.rule("NOT_EMPLOYED", "You are not employed on " + today);
        }
        periods.assertOpen(companyId, today);
        Optional<RecordView> existing = find(companyId, employeeId, today);
        if (existing.isPresent()) {
            throw ApiException.conflict("ALREADY_CHECKED_IN", existing.get().clockInAt() != null
                    ? "You already checked in today" : "Today is already recorded as " + existing.get().status().toLowerCase());
        }
        UUID id = jdbc.sql("""
                insert into payflow.attendance_records (company_id, employee_id, work_date, status, clock_in_at, source, recorded_by)
                values (:c, :e, :d, 'PRESENT', clock_timestamp(), 'WEB', :u) returning id
                """).param("c", companyId).param("e", employeeId).param("d", today).param("u", actor).query(UUID.class).single();
        audit.record("ATTENDANCE_CHECKED_IN", "ATTENDANCE", id, null, Map.of("workDate", today.toString()));
        return get(companyId, id);
    }

    @Transactional
    public RecordView checkOut(UUID companyId, UUID actor, UUID employeeId) {
        LocalDate today = calendar.today(companyId, employeeId);
        RecordView record = find(companyId, employeeId, today)
                .filter(r -> r.clockInAt() != null)
                .orElseThrow(() -> ApiException.conflict("NOT_CHECKED_IN", "Check in before checking out"));
        if (record.clockOutAt() != null) {
            throw ApiException.conflict("ALREADY_CHECKED_OUT", "You already checked out today");
        }
        OffsetDateTime now = jdbc.sql("select clock_timestamp()").query(OffsetDateTime.class).single();
        Day day = calendar.day(companyId, employeeId, today);
        int[] minutes = minutes(record.clockInAt(), now, day);
        jdbc.sql("""
                update payflow.attendance_records set clock_out_at = :out, worked_minutes = :w, overtime_minutes = :o, version = version + 1
                where company_id = :c and id = :id and clock_out_at is null
                """).param("out", now).param("w", minutes[0]).param("o", minutes[1]).param("c", companyId).param("id", record.id()).update();
        audit.record("ATTENDANCE_CHECKED_OUT", "ATTENDANCE", record.id(), null, Map.of("workedMinutes", minutes[0]));
        return get(companyId, record.id());
    }

    @Transactional
    public RecordView upsertManual(UUID companyId, UUID actor, UUID actorEmployeeId, ManualRequest r) {
        assertNotSelf(actorEmployeeId, r.employeeId());
        return write(companyId, actor, r.employeeId(), r.workDate(), r.status(), r.clockInAt(), r.clockOutAt(), r.note(), "MANUAL", r.version());
    }

    RecordView write(UUID companyId, UUID actor, UUID employeeId, LocalDate date, String status, OffsetDateTime in, OffsetDateTime out,
            String note, String source, Long version) {
        EmployeeFacts emp = calendar.employee(companyId, employeeId);
        if ("PENDING_REVIEW".equals(emp.status())) {
            throw ApiException.rule("NOT_EMPLOYED", "The employee has not been approved yet");
        }
        Day day = calendar.day(companyId, employeeId, date);
        if (!day.employed()) {
            throw ApiException.validation("workDate", "is outside the employee's employment dates");
        }
        if (date.isAfter(calendar.today(companyId, employeeId))) {
            throw ApiException.validation("workDate", "cannot be in the future");
        }
        validateClocks(status, in, out, date, day);
        periods.assertOpen(companyId, date);
        int[] minutes = in != null && out != null ? minutes(in, out, day) : new int[] {0, 0};
        Optional<RecordView> existing = find(companyId, employeeId, date);
        UUID id;
        Map<String, Object> before = existing.map(AttendanceService::snapshot).orElse(null);
        if (existing.isPresent()) {
            RecordView current = existing.get();
            if ("LEAVE".equals(current.source())) {
                throw ApiException.conflict("LEAVE_RECORD", "This day comes from approved leave; cancel the leave instead");
            }
            if ("MANUAL".equals(source) && (version == null || version != current.version())) {
                throw ApiException.conflict("STALE_UPDATE", "The attendance record changed; reload and try again");
            }
            int updated = jdbc.sql("""
                    update payflow.attendance_records set status = :s, clock_in_at = :in, clock_out_at = :out, worked_minutes = :w,
                        overtime_minutes = :o, source = :src, note = :note, recorded_by = :u, version = version + 1
                    where company_id = :c and id = :id and version = :v
                    """).param("s", status).param("in", in).param("out", out).param("w", minutes[0]).param("o", minutes[1])
                    .param("src", source).param("note", blank(note)).param("u", actor).param("c", companyId).param("id", current.id())
                    .param("v", current.version()).update();
            if (updated != 1) {
                throw ApiException.conflict("STALE_UPDATE", "The attendance record changed; reload and try again");
            }
            id = current.id();
        } else {
            id = jdbc.sql("""
                    insert into payflow.attendance_records (company_id, employee_id, work_date, status, clock_in_at, clock_out_at,
                        worked_minutes, overtime_minutes, source, note, recorded_by)
                    values (:c, :e, :d, :s, :in, :out, :w, :o, :src, :note, :u) returning id
                    """).param("c", companyId).param("e", employeeId).param("d", date).param("s", status).param("in", in).param("out", out)
                    .param("w", minutes[0]).param("o", minutes[1]).param("src", source).param("note", blank(note)).param("u", actor)
                    .query(UUID.class).single();
        }
        RecordView after = get(companyId, id);
        audit.record(existing.isPresent() ? "ATTENDANCE_UPDATED" : "ATTENDANCE_CREATED", "ATTENDANCE", id,
                AuditService.change(before, snapshot(after)), Map.of("source", source));
        return after;
    }

    @Transactional
    public void delete(UUID companyId, UUID actorEmployeeId, UUID id, long version) {
        RecordView current = get(companyId, id);
        assertNotSelf(actorEmployeeId, current.employeeId());
        if ("LEAVE".equals(current.source())) {
            throw ApiException.conflict("LEAVE_RECORD", "This day comes from approved leave; cancel the leave instead");
        }
        periods.assertOpen(companyId, current.workDate());
        boolean referenced = jdbc.sql("select exists (select 1 from payflow.attendance_corrections where company_id = :c and attendance_id = :id)")
                .param("c", companyId).param("id", id).query(Boolean.class).single();
        if (referenced) {
            throw ApiException.conflict("RECORD_IN_USE", "A correction request refers to this record; update it instead");
        }
        int rows = jdbc.sql("delete from payflow.attendance_records where company_id = :c and id = :id and version = :v")
                .param("c", companyId).param("id", id).param("v", version).update();
        if (rows != 1) {
            throw ApiException.conflict("STALE_UPDATE", "The attendance record changed; reload and try again");
        }
        audit.record("ATTENDANCE_DELETED", "ATTENDANCE", id, AuditService.change(snapshot(current), null), null);
    }

    @Transactional(readOnly = true)
    public RecordView get(UUID companyId, UUID id) {
        return jdbc.sql(SELECT + " where a.company_id = :c and a.id = :id").param("c", companyId).param("id", id)
                .query(this::map).optional().orElseThrow(() -> ApiException.notFound("Attendance record"));
    }

    Optional<RecordView> find(UUID companyId, UUID employeeId, LocalDate date) {
        return jdbc.sql(SELECT + " where a.company_id = :c and a.employee_id = :e and a.work_date = :d")
                .param("c", companyId).param("e", employeeId).param("d", date).query(this::map).optional();
    }

    static void assertNotSelf(UUID actorEmployeeId, UUID employeeId) {
        if (employeeId.equals(actorEmployeeId)) {
            throw ApiException.forbidden("SELF_ACTION_FORBIDDEN", "Your own attendance is changed through a correction request");
        }
    }

    static void validateClocks(String status, OffsetDateTime in, OffsetDateTime out, LocalDate date, Day day) {
        if (("ABSENT".equals(status) || "HOLIDAY".equals(status) || "WEEKEND".equals(status)) && (in != null || out != null)) {
            throw ApiException.validation("clockInAt", "must be empty for " + status.toLowerCase());
        }
        if (out != null && in == null) {
            throw ApiException.validation("clockOutAt", "needs a clock-in time");
        }
        if (in != null && out != null && out.isBefore(in)) {
            throw ApiException.validation("clockOutAt", "must be after clock-in");
        }
        if (in != null && !in.atZoneSameInstant(day.schedule().zone()).toLocalDate().equals(date)) {
            throw ApiException.validation("clockInAt", "must be on " + date + " in the schedule's time zone");
        }
        if (in != null && out != null && Duration.between(in, out).toMinutes() > 1440) {
            throw ApiException.validation("clockOutAt", "must be within 24 hours of clock-in");
        }
    }

    static int[] minutes(OffsetDateTime in, OffsetDateTime out, Day day) {
        int worked = (int) Math.min(1440, Math.max(0, Duration.between(in, out).toMinutes()));
        int overtime = day.scheduled() ? Math.max(0, worked - day.schedule().expectedMinutes()) : worked;
        return new int[] {worked, overtime};
    }

    static void checkRange(LocalDate from, LocalDate to, int maxDays) {
        if (from == null || to == null || to.isBefore(from)) {
            throw ApiException.validation("to", "must be on or after from");
        }
        if (from.plusDays(maxDays).isBefore(to)) {
            throw ApiException.validation("to", "range cannot exceed " + maxDays + " days");
        }
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    static Map<String, Object> snapshot(RecordView r) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("workDate", r.workDate().toString());
        map.put("status", r.status());
        map.put("clockInAt", r.clockInAt() == null ? null : r.clockInAt().toString());
        map.put("clockOutAt", r.clockOutAt() == null ? null : r.clockOutAt().toString());
        map.put("workedMinutes", r.workedMinutes());
        map.put("overtimeMinutes", r.overtimeMinutes());
        map.put("source", r.source());
        return map;
    }

    private RecordView map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new RecordView(rs.getObject("id", UUID.class), rs.getObject("employee_id", UUID.class), rs.getString("employee_name"),
                rs.getObject("work_date", LocalDate.class), rs.getString("status"), rs.getObject("clock_in_at", OffsetDateTime.class),
                rs.getObject("clock_out_at", OffsetDateTime.class), rs.getInt("worked_minutes"), rs.getInt("overtime_minutes"),
                rs.getString("source"), rs.getObject("leave_request_id", UUID.class), rs.getString("note"), rs.getString("schedule_zone"),
                rs.getLong("version"));
    }
}
