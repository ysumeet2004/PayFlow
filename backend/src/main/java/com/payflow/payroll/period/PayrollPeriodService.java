package com.payflow.payroll.period;

import com.payflow.audit.AuditService;
import com.payflow.payroll.settings.PayrollSettingsService;
import com.payflow.payroll.settings.PayrollSettingsView;
import com.payflow.shared.error.ApiException;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PayrollPeriodService {

    public record CreateRequest(@NotBlank @Pattern(regexp = "[0-9]{4}-(0[1-9]|1[0-2])") String code, LocalDate paymentDate) {
    }

    public record UpdateRequest(LocalDate paymentDate, LocalDate cutoffDate, Long version) {
    }

    public record Readiness(int eligibleEmployees, int missingSalary, int pendingLeave, int pendingCorrections, int pendingInputs,
            int unverifiedBank) {
    }

    public record PeriodView(UUID id, String code, String name, LocalDate periodStart, LocalDate periodEnd, LocalDate cutoffDate,
            LocalDate paymentDate, String status, OffsetDateTime lockedAt, OffsetDateTime finalizedAt, String latestRunStatus,
            long version) {
    }

    private static final String SELECT = """
            select p.*, (select r.status from payflow.payroll_runs r where r.company_id = p.company_id and r.period_id = p.id
                         and r.run_type = 'REGULAR' order by r.run_number desc limit 1) as run_status
            from payflow.payroll_periods p
            """;

    private final JdbcClient jdbc;
    private final PayrollSettingsService settings;
    private final AuditService audit;

    public PayrollPeriodService(JdbcClient jdbc, PayrollSettingsService settings, AuditService audit) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<PeriodView> list(UUID companyId) {
        return jdbc.sql(SELECT + " where p.company_id = :c order by p.period_start desc").param("c", companyId).query(this::map).list();
    }

    @Transactional(readOnly = true)
    public PeriodView get(UUID companyId, UUID id) {
        return jdbc.sql(SELECT + " where p.company_id = :c and p.id = :id").param("c", companyId).param("id", id).query(this::map)
                .optional().orElseThrow(() -> ApiException.notFound("Payroll period"));
    }

    public PeriodView lockedForUpdate(UUID companyId, UUID id) {
        jdbc.sql("select 1 from payflow.payroll_periods where company_id = :c and id = :id for update").param("c", companyId).param("id", id)
                .query(Integer.class).optional().orElseThrow(() -> ApiException.notFound("Payroll period"));
        return get(companyId, id);
    }

    @Transactional
    public PeriodView create(UUID companyId, UUID actor, CreateRequest r) {
        YearMonth month = YearMonth.parse(r.code());
        LocalDate start = month.atDay(1);
        LocalDate end = month.atEndOfMonth();
        PayrollSettingsView s = settings.effectiveOn(companyId, start)
                .orElseThrow(() -> ApiException.rule("PAYROLL_SETTINGS_MISSING", "Activate payroll settings that cover " + start + " first"));
        boolean exists = jdbc.sql("select exists (select 1 from payflow.payroll_periods where company_id = :c and code = :code)")
                .param("c", companyId).param("code", r.code()).query(Boolean.class).single();
        if (exists) {
            throw ApiException.conflict("PERIOD_EXISTS", "Payroll period " + r.code() + " already exists");
        }
        LocalDate payment = r.paymentDate() != null ? r.paymentDate() : paymentDate(companyId, s, month);
        if (payment.isBefore(start)) {
            throw ApiException.validation("paymentDate", "must be on or after " + start);
        }
        LocalDate cutoff = end.minusDays(s.cutoffDayOffset());
        UUID id = jdbc.sql("""
                insert into payflow.payroll_periods (company_id, code, name, period_start, period_end, cutoff_date, payment_date, created_by)
                values (:c, :code, :name, :start, :end, :cutoff, :pay, :u) returning id
                """).param("c", companyId).param("code", r.code())
                .param("name", month.getMonth().getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH) + " " + month.getYear())
                .param("start", start).param("end", end).param("cutoff", cutoff).param("pay", payment).param("u", actor).query(UUID.class).single();
        audit.record("PAYROLL_PERIOD_CREATED", "PAYROLL_PERIOD", id, null, Map.of("code", r.code()));
        return get(companyId, id);
    }

    @Transactional
    public PeriodView update(UUID companyId, UUID id, UpdateRequest r) {
        PeriodView p = lockedForUpdate(companyId, id);
        if (!"OPEN".equals(p.status())) {
            throw ApiException.conflict("PERIOD_LOCKED", "Only open periods can change");
        }
        LocalDate cutoff = r.cutoffDate() == null ? p.cutoffDate() : r.cutoffDate();
        LocalDate payment = r.paymentDate() == null ? p.paymentDate() : r.paymentDate();
        if (cutoff.isBefore(p.periodStart()) || cutoff.isAfter(p.periodEnd())) {
            throw ApiException.validation("cutoffDate", "must fall inside the period");
        }
        if (payment.isBefore(p.periodStart())) {
            throw ApiException.validation("paymentDate", "must be on or after " + p.periodStart());
        }
        int rows = jdbc.sql("""
                update payflow.payroll_periods set cutoff_date = :cutoff, payment_date = :pay, version = version + 1
                where company_id = :c and id = :id and version = :v
                """).param("cutoff", cutoff).param("pay", payment).param("c", companyId).param("id", id)
                .param("v", com.payflow.shared.api.Versions.require(r.version())).update();
        if (rows != 1) {
            throw ApiException.conflict("STALE_UPDATE", "The period changed; reload and try again");
        }
        audit.record("PAYROLL_PERIOD_UPDATED", "PAYROLL_PERIOD", id, null, Map.of("cutoffDate", cutoff.toString(), "paymentDate", payment.toString()));
        return get(companyId, id);
    }

    @Transactional
    public PeriodView lock(UUID companyId, UUID actor, UUID id, long version) {
        PeriodView p = lockedForUpdate(companyId, id);
        if (p.version() != version) {
            throw ApiException.conflict("STALE_UPDATE", "The period changed; reload and try again");
        }
        lockInternal(companyId, actor, p);
        return get(companyId, id);
    }

    public void lockInternal(UUID companyId, UUID actor, PeriodView p) {
        if (!"OPEN".equals(p.status())) {
            if ("LOCKED".equals(p.status())) {
                return;
            }
            throw ApiException.conflict("INVALID_TRANSITION", "The period is " + p.status().toLowerCase());
        }
        boolean earlierOpen = jdbc.sql("""
                select exists (select 1 from payflow.payroll_periods where company_id = :c and period_start < :s and status <> 'FINALIZED')
                """).param("c", companyId).param("s", p.periodStart()).query(Boolean.class).single();
        if (earlierOpen) {
            throw ApiException.rule("EARLIER_PERIOD_OPEN", "Finalize earlier payroll periods first");
        }
        jdbc.sql("""
                update payflow.payroll_periods set status = 'LOCKED', locked_at = now(), locked_by = :u, version = version + 1
                where company_id = :c and id = :id
                """).param("u", actor).param("c", companyId).param("id", p.id()).update();
        audit.record("PAYROLL_PERIOD_LOCKED", "PAYROLL_PERIOD", p.id());
    }

    @Transactional
    public PeriodView unlock(UUID companyId, UUID id, long version) {
        PeriodView p = lockedForUpdate(companyId, id);
        if (!"LOCKED".equals(p.status())) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only locked periods can be unlocked");
        }
        if (p.version() != version) {
            throw ApiException.conflict("STALE_UPDATE", "The period changed; reload and try again");
        }
        if (p.latestRunStatus() != null && Set.of("SUBMITTED", "APPROVED").contains(p.latestRunStatus())) {
            throw ApiException.conflict("RUN_IN_REVIEW", "Withdraw or reject the submitted run before unlocking");
        }
        jdbc.sql("""
                update payflow.payroll_periods set status = 'OPEN', locked_at = null, locked_by = null, version = version + 1
                where company_id = :c and id = :id
                """).param("c", companyId).param("id", id).update();
        audit.record("PAYROLL_PERIOD_UNLOCKED", "PAYROLL_PERIOD", id);
        return get(companyId, id);
    }

    @Transactional
    public void delete(UUID companyId, UUID id, long version) {
        PeriodView p = lockedForUpdate(companyId, id);
        if (p.version() != version) {
            throw ApiException.conflict("STALE_UPDATE", "The period changed; reload and try again");
        }
        boolean used = jdbc.sql("""
                select exists (select 1 from payflow.payroll_runs where company_id = :c and period_id = :p)
                    or exists (select 1 from payflow.payroll_variable_inputs where company_id = :c and period_id = :p and status = 'APPROVED')
                """).param("c", companyId).param("p", id).query(Boolean.class).single();
        if (!"OPEN".equals(p.status()) || used) {
            throw ApiException.conflict("PERIOD_IN_USE", "Only open periods without runs or approved inputs can be deleted");
        }
        jdbc.sql("delete from payflow.payroll_variable_inputs where company_id = :c and period_id = :id and status <> 'APPROVED'")
                .param("c", companyId).param("id", id).update();
        jdbc.sql("delete from payflow.payroll_periods where company_id = :c and id = :id").param("c", companyId).param("id", id).update();
        audit.record("PAYROLL_PERIOD_DELETED", "PAYROLL_PERIOD", id, null, Map.of("code", p.code()));
    }

    @Transactional(readOnly = true)
    public Readiness readiness(UUID companyId, UUID id) {
        PeriodView p = get(companyId, id);
        Map<String, Object> params = Map.of("c", companyId, "s", p.periodStart(), "e", p.periodEnd(), "p", id);
        String eligible = """
                from payflow.employees e where e.company_id = :c and e.payroll_eligible and e.hire_date is not null and e.hire_date <= :e
                  and (e.termination_date is null or e.termination_date >= :s) and e.employment_status <> 'PENDING_REVIEW'
                """;
        int count = jdbc.sql("select count(*) " + eligible).params(params).query(Integer.class).single();
        int missing = jdbc.sql("select count(*) " + eligible + """
                 and not exists (select 1 from payflow.salary_assignments a where a.company_id = e.company_id and a.employee_id = e.id
                   and a.effective_from <= :e and (a.effective_to is null or a.effective_to >= :s))
                """).params(params).query(Integer.class).single();
        int leave = jdbc.sql("""
                select count(*) from payflow.leave_requests where company_id = :c and status = 'PENDING' and start_date <= :e and end_date >= :s
                """).params(params).query(Integer.class).single();
        int corrections = jdbc.sql("""
                select count(*) from payflow.attendance_corrections where company_id = :c and status = 'PENDING' and work_date between :s and :e
                """).params(params).query(Integer.class).single();
        int inputs = jdbc.sql("select count(*) from payflow.payroll_variable_inputs where company_id = :c and period_id = :p and status = 'PENDING'")
                .params(params).query(Integer.class).single();
        int bank = jdbc.sql("select count(*) " + eligible + """
                 and not exists (select 1 from payflow.employee_bank_accounts b where b.company_id = e.company_id and b.employee_id = e.id
                   and b.status = 'VERIFIED')
                """).params(params).query(Integer.class).single();
        return new Readiness(count, missing, leave, corrections, inputs, bank);
    }

    LocalDate paymentDate(UUID companyId, PayrollSettingsView s, YearMonth month) {
        return switch (s.payDayRule()) {
            case "FIXED_DAY" -> month.atDay(s.payDay());
            case "LAST_DAY" -> month.atEndOfMonth();
            default -> {
                Set<DayOfWeek> working = Set.copyOf(s.workingDays());
                List<LocalDate> holidays = jdbc.sql("""
                        select holiday_date from payflow.holidays where company_id = :c and location_id is null and holiday_date between :s and :e
                        """).param("c", companyId).param("s", month.atDay(1)).param("e", month.atEndOfMonth()).query(LocalDate.class).list();
                LocalDate d = month.atEndOfMonth();
                while (d.getDayOfMonth() > 1 && (!working.contains(d.getDayOfWeek()) || holidays.contains(d))) {
                    d = d.minusDays(1);
                }
                yield d;
            }
        };
    }

    private PeriodView map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new PeriodView(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"),
                rs.getObject("period_start", LocalDate.class), rs.getObject("period_end", LocalDate.class),
                rs.getObject("cutoff_date", LocalDate.class), rs.getObject("payment_date", LocalDate.class), rs.getString("status"),
                rs.getObject("locked_at", OffsetDateTime.class), rs.getObject("finalized_at", OffsetDateTime.class), rs.getString("run_status"),
                rs.getLong("version"));
    }
}
