package com.payflow.payroll.settings;

import com.payflow.shared.time.WorkingDays;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class PayrollSettingsRepository {

    private static final String COLUMNS = """
            id, version_no, status, effective_from, pay_frequency, pay_day_rule, pay_day, cutoff_day_offset, proration_basis,
            standard_minutes_per_day, overtime_enabled, overtime_multiplier, overtime_base_component_code, net_rounding,
            separation_of_duties, publish_payslips_on, missing_attendance_policy, working_days, activated_at, updated_at, version
            """;

    private final JdbcClient jdbc;

    public PayrollSettingsRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<PayrollSettingsView> all(UUID companyId) {
        return jdbc.sql("select " + COLUMNS + " from payflow.payroll_settings_versions where company_id = :c order by version_no desc")
                .param("c", companyId).query(this::map).list();
    }

    public Optional<PayrollSettingsView> byStatus(UUID companyId, String status, boolean forUpdate) {
        return jdbc.sql("select " + COLUMNS + " from payflow.payroll_settings_versions where company_id = :c and status = :s"
                        + (forUpdate ? " for update" : ""))
                .param("c", companyId).param("s", status).query(this::map).optional();
    }

    public Optional<PayrollSettingsView> effectiveOn(UUID companyId, LocalDate date) {
        return jdbc.sql("select " + COLUMNS + """
                 from payflow.payroll_settings_versions
                where company_id = :c and status in ('ACTIVE', 'RETIRED') and effective_from <= :d
                order by effective_from desc, version_no desc limit 1
                """).param("c", companyId).param("d", date).query(this::map).optional();
    }

    public int nextVersionNo(UUID companyId) {
        return jdbc.sql("select coalesce(max(version_no), 0) + 1 from payflow.payroll_settings_versions where company_id = :c")
                .param("c", companyId).query(Integer.class).single();
    }

    public void insertDraft(UUID companyId, int versionNo, PayrollSettingsRequest r, UUID actor) {
        jdbc.sql("""
                insert into payflow.payroll_settings_versions (company_id, version_no, status, effective_from, pay_day_rule, pay_day,
                    cutoff_day_offset, proration_basis, standard_minutes_per_day, overtime_enabled, overtime_multiplier,
                    overtime_base_component_code, net_rounding, separation_of_duties, publish_payslips_on,
                    missing_attendance_policy, working_days, created_by)
                values (:c, :v, 'DRAFT', :from, :rule, :day, :cutoff, :basis, :minutes, :ot, :mult, :otbase, :rounding, :sod,
                    :publish, :missing, :days, :actor)
                """)
                .params(params(r))
                .param("c", companyId).param("v", versionNo).param("actor", actor)
                .update();
    }

    public boolean updateDraft(UUID companyId, UUID id, long expectedVersion, PayrollSettingsRequest r) {
        return jdbc.sql("""
                update payflow.payroll_settings_versions set effective_from = :from, pay_day_rule = :rule, pay_day = :day,
                    cutoff_day_offset = :cutoff, proration_basis = :basis, standard_minutes_per_day = :minutes,
                    overtime_enabled = :ot, overtime_multiplier = :mult, overtime_base_component_code = :otbase,
                    net_rounding = :rounding, separation_of_duties = :sod, publish_payslips_on = :publish,
                    missing_attendance_policy = :missing, working_days = :days, version = version + 1
                where company_id = :c and id = :id and status = 'DRAFT' and version = :expected
                """)
                .params(params(r))
                .param("c", companyId).param("id", id).param("expected", expectedVersion)
                .update() == 1;
    }

    public boolean retire(UUID companyId, UUID id) {
        return jdbc.sql("""
                update payflow.payroll_settings_versions set status = 'RETIRED', version = version + 1
                where company_id = :c and id = :id and status = 'ACTIVE'
                """).param("c", companyId).param("id", id).update() == 1;
    }

    public boolean activate(UUID companyId, UUID id, UUID actor) {
        return jdbc.sql("""
                update payflow.payroll_settings_versions set status = 'ACTIVE', activated_by = :actor, activated_at = now(),
                    version = version + 1
                where company_id = :c and id = :id and status = 'DRAFT'
                """).param("c", companyId).param("id", id).param("actor", actor).update() == 1;
    }

    public boolean deleteDraft(UUID companyId, UUID id) {
        return jdbc.sql("delete from payflow.payroll_settings_versions where company_id = :c and id = :id and status = 'DRAFT'")
                .param("c", companyId).param("id", id).update() == 1;
    }

    public Optional<LocalDate> latestClosedPeriodStart(UUID companyId) {
        return jdbc.sql("select max(period_start) from payflow.payroll_periods where company_id = :c and status <> 'OPEN'")
                .param("c", companyId).query(LocalDate.class).optional();
    }

    public boolean hasFinalizedRuns(UUID companyId) {
        return jdbc.sql("select exists (select 1 from payflow.payroll_runs where company_id = :c and status = 'FINALIZED')")
                .param("c", companyId).query(Boolean.class).single();
    }

    public int defaultScheduleMask(UUID companyId) {
        return jdbc.sql("select working_days from payflow.work_schedules where company_id = :c and is_default")
                .param("c", companyId).query(Integer.class).optional().orElse(31);
    }

    public boolean updateDefaultSchedule(UUID companyId, int mask, int minutes) {
        return jdbc.sql("""
                update payflow.work_schedules set working_days = :mask, expected_minutes = :minutes, version = version + 1
                where company_id = :c and is_default
                """).param("mask", mask).param("minutes", minutes).param("c", companyId).update() == 1;
    }

    private static Map<String, Object> params(PayrollSettingsRequest r) {
        Map<String, Object> p = new HashMap<>();
        p.put("from", r.effectiveFrom());
        p.put("rule", r.payDayRule());
        p.put("day", "FIXED_DAY".equals(r.payDayRule()) ? r.payDay() : null);
        p.put("cutoff", r.cutoffDayOffset());
        p.put("basis", r.prorationBasis());
        p.put("minutes", r.standardMinutesPerDay());
        p.put("ot", r.overtimeEnabled());
        p.put("mult", r.overtimeMultiplier());
        p.put("otbase", r.overtimeBaseComponentCode());
        p.put("rounding", r.netRounding());
        p.put("sod", r.separationOfDuties());
        p.put("publish", r.publishPayslipsOn());
        p.put("missing", r.missingAttendancePolicy());
        p.put("days", WorkingDays.toMask(r.workingDays()));
        return p;
    }

    private PayrollSettingsView map(ResultSet rs, int row) throws SQLException {
        return new PayrollSettingsView(
                rs.getObject("id", UUID.class),
                rs.getInt("version_no"),
                rs.getString("status"),
                rs.getObject("effective_from", LocalDate.class),
                rs.getString("pay_frequency"),
                rs.getString("pay_day_rule"),
                rs.getObject("pay_day", Integer.class),
                rs.getInt("cutoff_day_offset"),
                rs.getString("proration_basis"),
                rs.getInt("standard_minutes_per_day"),
                rs.getBoolean("overtime_enabled"),
                rs.getObject("overtime_multiplier", BigDecimal.class),
                rs.getString("overtime_base_component_code"),
                rs.getString("net_rounding"),
                rs.getBoolean("separation_of_duties"),
                rs.getString("publish_payslips_on"),
                rs.getString("missing_attendance_policy"),
                WorkingDays.fromMask(rs.getInt("working_days")),
                rs.getObject("activated_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class),
                rs.getLong("version"));
    }
}
