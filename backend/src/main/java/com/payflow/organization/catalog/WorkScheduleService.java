package com.payflow.organization.catalog;

import com.payflow.audit.AuditService;
import com.payflow.shared.time.WorkingDays;
import com.payflow.shared.error.ApiException;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WorkScheduleService {

    public record WorkScheduleRequest(
            @NotBlank @Size(min = 2, max = 80) String name,
            @NotBlank @Size(max = 64) String timezone,
            @NotEmpty Set<DayOfWeek> workingDays,
            @NotNull @Min(1) @Max(1440) Integer expectedMinutes,
            Long version) {
    }

    public record WorkScheduleView(UUID id, String name, String timezone, List<DayOfWeek> workingDays, int expectedMinutes,
            boolean isDefault, String status, long assignedEmployees, long version) {
    }

    private static final String SELECT = """
            select w.*, (select count(distinct a.employee_id) from payflow.employee_schedule_assignments a
                         where a.company_id = w.company_id and a.schedule_id = w.id
                           and (a.effective_to is null or a.effective_to >= current_date)) as assigned
            from payflow.work_schedules w
            """;

    private final JdbcClient jdbc;
    private final AuditService audit;

    public WorkScheduleService(JdbcClient jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<WorkScheduleView> list(UUID companyId, boolean includeArchived) {
        return jdbc.sql(SELECT + " where w.company_id = :c and (:all or w.status = 'ACTIVE') order by w.is_default desc, lower(w.name)")
                .param("c", companyId).param("all", includeArchived).query(this::map).list();
    }

    @Transactional(readOnly = true)
    public WorkScheduleView get(UUID companyId, UUID id) {
        return jdbc.sql(SELECT + " where w.company_id = :c and w.id = :id").param("c", companyId).param("id", id)
                .query(this::map).optional().orElseThrow(() -> ApiException.notFound("Work schedule"));
    }

    @Transactional
    public WorkScheduleView create(UUID companyId, WorkScheduleRequest r) {
        validate(r);
        UUID id = jdbc.sql("""
                insert into payflow.work_schedules (company_id, name, timezone, working_days, expected_minutes)
                values (:c, :name, :tz, :days, :minutes) returning id
                """).param("c", companyId).param("name", r.name().trim()).param("tz", r.timezone())
                .param("days", WorkingDays.toMask(r.workingDays())).param("minutes", r.expectedMinutes()).query(UUID.class).single();
        audit.record("WORK_SCHEDULE_CREATED", "WORK_SCHEDULE", id, null, Map.of("name", r.name().trim()));
        return get(companyId, id);
    }

    @Transactional
    public WorkScheduleView update(UUID companyId, UUID id, WorkScheduleRequest r) {
        validate(r);
        WorkScheduleView before = get(companyId, id);
        boolean daysChanged = !before.workingDays().equals(WorkingDays.fromMask(WorkingDays.toMask(r.workingDays())))
                || before.expectedMinutes() != r.expectedMinutes();
        if (daysChanged && usedInFinalizedPayroll(companyId, id, before.isDefault())) {
            throw ApiException.conflict("SCHEDULE_IN_USE", "Create a new schedule instead: this one was used in finalized payroll");
        }
        int rows = jdbc.sql("""
                update payflow.work_schedules set name = :name, timezone = :tz, working_days = :days, expected_minutes = :minutes,
                    version = version + 1
                where company_id = :c and id = :id and version = :v
                """).param("name", r.name().trim()).param("tz", r.timezone()).param("days", WorkingDays.toMask(r.workingDays()))
                .param("minutes", r.expectedMinutes()).param("c", companyId).param("id", id)
                .param("v", com.payflow.shared.api.Versions.require(r.version())).update();
        if (rows != 1) {
            throw ApiException.conflict("STALE_UPDATE", "The schedule was changed by someone else; reload and try again");
        }
        WorkScheduleView after = get(companyId, id);
        audit.record("WORK_SCHEDULE_UPDATED", "WORK_SCHEDULE", id, AuditService.change(
                Map.of("name", before.name(), "workingDays", before.workingDays().toString(), "expectedMinutes", before.expectedMinutes()),
                Map.of("name", after.name(), "workingDays", after.workingDays().toString(), "expectedMinutes", after.expectedMinutes())), null);
        return after;
    }

    @Transactional
    public WorkScheduleView setArchived(UUID companyId, UUID id, boolean archived) {
        WorkScheduleView current = get(companyId, id);
        if (archived && current.isDefault()) {
            throw ApiException.conflict("DEFAULT_SCHEDULE", "The default schedule cannot be archived");
        }
        if (archived && current.assignedEmployees() > 0) {
            throw ApiException.conflict("SCHEDULE_IN_USE", "Employees are still assigned to this schedule");
        }
        jdbc.sql("update payflow.work_schedules set status = :s, version = version + 1 where company_id = :c and id = :id")
                .param("s", archived ? "ARCHIVED" : "ACTIVE").param("c", companyId).param("id", id).update();
        audit.record(archived ? "WORK_SCHEDULE_ARCHIVED" : "WORK_SCHEDULE_RESTORED", "WORK_SCHEDULE", id);
        return get(companyId, id);
    }

    @Transactional
    public WorkScheduleView makeDefault(UUID companyId, UUID id) {
        WorkScheduleView target = get(companyId, id);
        if (!"ACTIVE".equals(target.status())) {
            throw ApiException.rule("SCHEDULE_ARCHIVED", "Restore the schedule before making it the default");
        }
        jdbc.sql("update payflow.work_schedules set is_default = false, version = version + 1 where company_id = :c and is_default and id <> :id")
                .param("c", companyId).param("id", id).update();
        jdbc.sql("update payflow.work_schedules set is_default = true, version = version + 1 where company_id = :c and id = :id")
                .param("c", companyId).param("id", id).update();
        audit.record("WORK_SCHEDULE_DEFAULT_CHANGED", "WORK_SCHEDULE", id);
        return get(companyId, id);
    }

    private boolean usedInFinalizedPayroll(UUID companyId, UUID scheduleId, boolean isDefault) {
        return jdbc.sql("""
                select exists (select 1 from payflow.payroll_runs r where r.company_id = :c and r.status = 'FINALIZED')
                   and (:isDefault or exists (select 1 from payflow.employee_schedule_assignments a
                                              where a.company_id = :c and a.schedule_id = :id))
                """).param("c", companyId).param("id", scheduleId).param("isDefault", isDefault).query(Boolean.class).single();
    }

    private static void validate(WorkScheduleRequest r) {
        try {
            ZoneId.of(r.timezone());
        } catch (DateTimeException ex) {
            throw ApiException.validation("timezone", "is not a valid IANA time zone");
        }
    }

    private WorkScheduleView map(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new WorkScheduleView(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("timezone"),
                WorkingDays.fromMask(rs.getInt("working_days")), rs.getInt("expected_minutes"), rs.getBoolean("is_default"),
                rs.getString("status"), rs.getLong("assigned"), rs.getLong("version"));
    }
}
