package com.payflow.attendance;

import com.payflow.shared.error.ApiException;
import com.payflow.shared.time.WorkingDays;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class WorkCalendar {

    public record Schedule(UUID id, String name, int workingDays, int expectedMinutes, ZoneId zone) {
    }

    public record Day(LocalDate date, Schedule schedule, boolean employed, boolean workingDay, String holiday) {

        public boolean scheduled() {
            return employed && workingDay && holiday == null;
        }
    }

    public record EmployeeFacts(UUID id, String status, LocalDate hireDate, LocalDate terminationDate, UUID locationId,
            UUID reportingManagerId, String fullName) {
    }

    private record Assignment(UUID scheduleId, LocalDate from, LocalDate to) {
    }

    private final JdbcClient jdbc;

    public WorkCalendar(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public EmployeeFacts employee(UUID companyId, UUID employeeId) {
        return jdbc.sql("""
                select id, employment_status, hire_date, termination_date, location_id, reporting_manager_id,
                       first_name || ' ' || last_name
                from payflow.employees where company_id = :c and id = :e
                """).param("c", companyId).param("e", employeeId)
                .query((rs, n) -> new EmployeeFacts(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, LocalDate.class),
                        rs.getObject(4, LocalDate.class), rs.getObject(5, UUID.class), rs.getObject(6, UUID.class), rs.getString(7)))
                .optional().orElseThrow(() -> ApiException.notFound("Employee"));
    }

    public Day day(UUID companyId, UUID employeeId, LocalDate date) {
        return days(companyId, employeeId, date, date).get(0);
    }

    public List<Day> days(UUID companyId, UUID employeeId, LocalDate from, LocalDate to) {
        EmployeeFacts emp = employee(companyId, employeeId);
        Map<UUID, Schedule> schedules = new HashMap<>();
        Schedule[] fallback = new Schedule[1];
        jdbc.sql("select id, name, working_days, expected_minutes, timezone, is_default from payflow.work_schedules where company_id = :c")
                .param("c", companyId).query((rs, n) -> {
                    Schedule s = new Schedule(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3), rs.getInt(4), ZoneId.of(rs.getString(5)));
                    schedules.put(s.id(), s);
                    if (rs.getBoolean(6)) {
                        fallback[0] = s;
                    }
                    return null;
                }).list();
        if (fallback[0] == null) {
            throw ApiException.rule("NO_DEFAULT_SCHEDULE", "Set a default work schedule first");
        }
        List<Assignment> assignments = jdbc.sql("""
                select schedule_id, effective_from, effective_to from payflow.employee_schedule_assignments
                where company_id = :c and employee_id = :e and effective_from <= :to and (effective_to is null or effective_to >= :from)
                """).param("c", companyId).param("e", employeeId).param("from", from).param("to", to)
                .query((rs, n) -> new Assignment(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class), rs.getObject(3, LocalDate.class)))
                .list();
        Map<LocalDate, String> holidays = new HashMap<>();
        jdbc.sql("""
                select holiday_date, name from payflow.holidays
                where company_id = :c and holiday_date between :from and :to and (location_id is null or location_id = :loc)
                """).param("c", companyId).param("from", from).param("to", to).param("loc", emp.locationId())
                .query((rs, n) -> holidays.put(rs.getObject(1, LocalDate.class), rs.getString(2))).list();
        List<Day> days = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            LocalDate date = d;
            Schedule schedule = assignments.stream()
                    .filter(a -> !a.from().isAfter(date) && (a.to() == null || !a.to().isBefore(date)))
                    .map(a -> schedules.get(a.scheduleId())).findFirst().orElse(fallback[0]);
            boolean employed = emp.hireDate() != null && !date.isBefore(emp.hireDate())
                    && (emp.terminationDate() == null || !date.isAfter(emp.terminationDate()));
            days.add(new Day(date, schedule, employed, WorkingDays.isWorking(schedule.workingDays(), date.getDayOfWeek()), holidays.get(date)));
        }
        return days;
    }

    public LocalDate today(UUID companyId, UUID employeeId) {
        LocalDate guess = LocalDate.now(ZoneId.of("UTC"));
        return LocalDate.now(day(companyId, employeeId, guess).schedule().zone());
    }
}
