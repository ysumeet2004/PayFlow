package com.payflow.payroll.run;

import com.payflow.audit.AuditService;
import com.payflow.payroll.period.PayrollPeriodService;
import com.payflow.payroll.period.PayrollPeriodService.PeriodView;
import com.payflow.payroll.run.PayrollCalculator.EmployeeResult;
import com.payflow.payroll.run.PayrollCalculator.Issue;
import com.payflow.payroll.run.PayrollCalculator.Outcome;
import com.payflow.payroll.run.PayrollEngine.OutLine;
import com.payflow.payroll.settings.PayrollSettingsService;
import com.payflow.payroll.settings.PayrollSettingsView;
import com.payflow.shared.error.ApiException;
import com.payflow.shared.event.Notify;
import com.payflow.shared.money.Money;
import com.payflow.shared.security.AuthPrincipal;
import com.payflow.shared.time.CompanyClock;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Service
public class PayrollRunService {

    public record RunView(UUID id, UUID periodId, String periodCode, LocalDate periodStart, LocalDate periodEnd, int runNumber, String runType,
            String status, int calculationVersion, UUID settingsVersionId, String currency, int employeeCount, BigDecimal totalGross, BigDecimal totalDeductions,
            BigDecimal totalEmployerContributions, BigDecimal totalRounding, BigDecimal totalNet, int blockingExceptionCount,
            int warningExceptionCount, int openWarningCount, UUID createdBy, UUID calculatedBy, UUID submittedBy, UUID approvedBy,
            OffsetDateTime calculatedAt, OffsetDateTime submittedAt, OffsetDateTime approvedAt, OffsetDateTime finalizedAt,
            String voidReason, OffsetDateTime createdAt, long version) {
    }

    public record ResultSummary(UUID id, UUID employeeId, String employeeCode, String employeeName, String department, BigDecimal grossPay,
            BigDecimal totalDeductions, BigDecimal employerContributions, BigDecimal netPay, BigDecimal roundingAdjustment,
            BigDecimal denominatorDays, BigDecimal employedDays, BigDecimal lopDays, BigDecimal payableDays) {
    }

    public record LineView(String lineType, String componentCode, String componentName, BigDecimal amount, BigDecimal fullAmount,
            String formula) {
    }

    public record ResultDetail(ResultSummary summary, List<LineView> lines, Map<String, Object> snapshot, List<ExceptionView> exceptions) {
    }

    public record ExceptionView(UUID id, UUID employeeId, String employeeName, String severity, String code, String message, String status,
            String resolutionNote, OffsetDateTime resolvedAt, long version) {
    }

    public record EventView(String action, String fromStatus, String toStatus, String comment, String actorName, int calculationVersion,
            OffsetDateTime createdAt) {
    }

    public record DepartmentTotal(String department, int headcount, BigDecimal gross, BigDecimal deductions, BigDecimal net) {
    }

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };
    private static final String RUN_SELECT = """
            select r.*, p.code as period_code, p.period_start, p.period_end,
                   (select count(*) from payflow.payroll_exceptions x where x.company_id = r.company_id and x.run_id = r.id
                      and x.calculation_version = r.calculation_version and x.severity = 'WARNING' and x.status = 'OPEN') as open_warnings
            from payflow.payroll_runs r join payflow.payroll_periods p on p.company_id = r.company_id and p.id = r.period_id
            """;
    private static final String RESULT_SELECT = """
            select res.*, e.employee_code, e.first_name || ' ' || e.last_name as employee_name,
                   res.snapshot -> 'employee' ->> 'department' as department
            from payflow.payroll_results res join payflow.employees e on e.company_id = res.company_id and e.id = res.employee_id
            """;

    private final JdbcClient jdbc;
    private final PayrollPeriodService periods;
    private final PayrollSettingsService settings;
    private final PayrollCalculator calculator;
    private final CompanyClock clock;
    private final AuditService audit;
    private final ApplicationEventPublisher events;
    private final JsonMapper json;

    public PayrollRunService(JdbcClient jdbc, PayrollPeriodService periods, PayrollSettingsService settings, PayrollCalculator calculator,
            CompanyClock clock, AuditService audit, ApplicationEventPublisher events, JsonMapper json) {
        this.jdbc = jdbc;
        this.periods = periods;
        this.settings = settings;
        this.calculator = calculator;
        this.clock = clock;
        this.audit = audit;
        this.events = events;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public List<RunView> list(UUID companyId, UUID periodId) {
        return jdbc.sql(RUN_SELECT + """
                 where r.company_id = :c and (cast(:p as uuid) is null or r.period_id = :p)
                 order by p.period_start desc, r.run_number desc limit 200
                """).param("c", companyId).param("p", periodId).query(this::map).list();
    }

    @Transactional(readOnly = true)
    public RunView get(UUID companyId, UUID id) {
        return jdbc.sql(RUN_SELECT + " where r.company_id = :c and r.id = :id").param("c", companyId).param("id", id).query(this::map)
                .optional().orElseThrow(() -> ApiException.notFound("Payroll run"));
    }

    @Transactional
    public RunView create(AuthPrincipal principal, UUID periodId, String runType) {
        UUID companyId = principal.companyId();
        if (runType != null && !"REGULAR".equals(runType)) {
            throw ApiException.rule("RUN_TYPE_UNSUPPORTED", "Only regular payroll runs are supported in this version");
        }
        PeriodView period = periods.lockedForUpdate(companyId, periodId);
        if ("FINALIZED".equals(period.status())) {
            throw ApiException.conflict("PERIOD_LOCKED", "Payroll period " + period.code() + " is finalized");
        }
        boolean exists = jdbc.sql("""
                select exists (select 1 from payflow.payroll_runs where company_id = :c and period_id = :p and run_type = 'REGULAR'
                  and status <> 'VOID')
                """).param("c", companyId).param("p", periodId).query(Boolean.class).single();
        if (exists) {
            throw ApiException.conflict("RUN_EXISTS", "Payroll period " + period.code() + " already has a regular run");
        }
        PayrollSettingsView s = settings(companyId, period);
        String currency = jdbc.sql("select currency from payflow.companies where id = :c").param("c", companyId).query(String.class).single();
        int number = jdbc.sql("select coalesce(max(run_number), 0) + 1 from payflow.payroll_runs where company_id = :c and period_id = :p")
                .param("c", companyId).param("p", periodId).query(Integer.class).single();
        UUID id = jdbc.sql("""
                insert into payflow.payroll_runs (company_id, period_id, run_number, settings_version_id, currency, created_by)
                values (:c, :p, :n, :s, :cur, :u) returning id
                """).param("c", companyId).param("p", periodId).param("n", number).param("s", s.id()).param("cur", currency)
                .param("u", principal.userId()).query(UUID.class).single();
        event(companyId, id, 0, "CREATED", null, "DRAFT", null, principal.userId());
        audit.record("PAYROLL_RUN_CREATED", "PAYROLL_RUN", id, null, Map.of("period", period.code()));
        return get(companyId, id);
    }

    @Transactional
    public RunView calculate(AuthPrincipal principal, UUID id, long version) {
        UUID companyId = principal.companyId();
        RunView run = locked(companyId, id, version);
        if (!Set.of("DRAFT", "CALCULATED", "REJECTED").contains(run.status())) {
            throw ApiException.conflict("INVALID_TRANSITION", "A " + run.status().toLowerCase() + " run cannot be recalculated");
        }
        PeriodView period = periods.lockedForUpdate(companyId, run.periodId());
        periods.lockInternal(companyId, principal.userId(), period);
        period = periods.get(companyId, run.periodId());
        PayrollSettingsView s = settings(companyId, period);
        Outcome outcome = calculator.calculate(companyId, period, s, run.currency(), clock.today(companyId));
        int calcVersion = run.calculationVersion() + 1;
        jdbc.sql("update payflow.payroll_results set is_current = false where company_id = :c and run_id = :r and is_current")
                .param("c", companyId).param("r", id).update();
        jdbc.sql("""
                update payflow.payroll_exceptions set status = 'SUPERSEDED', resolved_at = null, version = version + 1
                where company_id = :c and run_id = :r and status <> 'SUPERSEDED'
                """).param("c", companyId).param("r", id).update();
        BigDecimal gross = BigDecimal.ZERO;
        BigDecimal deductions = BigDecimal.ZERO;
        BigDecimal employer = BigDecimal.ZERO;
        BigDecimal rounding = BigDecimal.ZERO;
        for (EmployeeResult r : outcome.results()) {
            UUID resultId = jdbc.sql("""
                    insert into payflow.payroll_results (company_id, run_id, employee_id, calculation_version, currency, gross_pay,
                        total_deductions, employer_contributions, net_pay, rounding_adjustment, denominator_days, employed_days, lop_days,
                        payable_days, snapshot)
                    values (:c, :r, :e, :v, :cur, :g, :d, :er, :n, :rd, :den, :emp, :lop, :pay, cast(:snap as jsonb)) returning id
                    """).param("c", companyId).param("r", id).param("e", r.employeeId()).param("v", calcVersion).param("cur", run.currency())
                    .param("g", r.result().gross()).param("d", r.result().deductions()).param("er", r.result().employerContributions())
                    .param("n", r.result().net()).param("rd", r.result().rounding()).param("den", r.denominator()).param("emp", r.employed())
                    .param("lop", r.lop()).param("pay", r.result().payableDays()).param("snap", json.writeValueAsString(r.snapshot()))
                    .query(UUID.class).single();
            for (OutLine line : r.result().lines()) {
                jdbc.sql("""
                        insert into payflow.payroll_result_lines (company_id, result_id, employee_id, line_type, component_code,
                            component_name, amount, full_amount, formula, sort_order)
                        values (:c, :res, :e, :t, :code, :name, :a, :full, :f, :o)
                        """).param("c", companyId).param("res", resultId).param("e", r.employeeId()).param("t", line.lineType())
                        .param("code", line.code()).param("name", line.name()).param("a", line.amount()).param("full", line.fullAmount())
                        .param("f", line.formula()).param("o", line.order()).update();
            }
            gross = gross.add(r.result().gross());
            deductions = deductions.add(r.result().deductions());
            employer = employer.add(r.result().employerContributions());
            rounding = rounding.add(r.result().rounding());
        }
        int blocking = 0;
        int warning = 0;
        for (Issue issue : outcome.issues()) {
            String message = issue.message().length() > 500 ? issue.message().substring(0, 500) : issue.message();
            jdbc.sql("""
                    insert into payflow.payroll_exceptions (company_id, run_id, calculation_version, employee_id, severity, code, message)
                    values (:c, :r, :v, :e, :s, :code, :m)
                    """).param("c", companyId).param("r", id).param("v", calcVersion).param("e", issue.employeeId())
                    .param("s", issue.severity()).param("code", issue.code()).param("m", message).update();
            if ("BLOCKING".equals(issue.severity())) {
                blocking++;
            } else {
                warning++;
            }
        }
        BigDecimal net = Money.of(gross.subtract(deductions).add(rounding));
        jdbc.sql("""
                update payflow.payroll_runs set status = 'CALCULATED', calculation_version = :v, calculated_at = now(), calculated_by = :u,
                    settings_version_id = :s, employee_count = :n, total_gross = :g, total_deductions = :d,
                    total_employer_contributions = :er, total_rounding = :rd, total_net = :net, blocking_exception_count = :b,
                    warning_exception_count = :w, notes = null, version = version + 1
                where company_id = :c and id = :id
                """).param("v", calcVersion).param("u", principal.userId()).param("s", s.id()).param("n", outcome.results().size())
                .param("g", Money.of(gross)).param("d", Money.of(deductions)).param("er", Money.of(employer)).param("rd", Money.of(rounding))
                .param("net", net).param("b", blocking).param("w", warning).param("c", companyId).param("id", id).update();
        String action = run.calculationVersion() == 0 ? "CALCULATED" : "RECALCULATED";
        event(companyId, id, calcVersion, action, run.status(), "CALCULATED", null, principal.userId());
        audit.record("PAYROLL_RUN_" + action, "PAYROLL_RUN", id, null,
                Map.of("calculationVersion", calcVersion, "employees", outcome.results().size(), "net", net.toPlainString(), "blocking", blocking));
        return get(companyId, id);
    }

    @Transactional
    public ExceptionView acknowledge(AuthPrincipal principal, UUID exceptionId, String note, long version) {
        UUID companyId = principal.companyId();
        record Row(UUID runId, int calcVersion, String severity, String status, long version) {
        }
        Row row = jdbc.sql("""
                select run_id, calculation_version, severity, status, version from payflow.payroll_exceptions
                where company_id = :c and id = :id for update
                """).param("c", companyId).param("id", exceptionId)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getInt(2), rs.getString(3), rs.getString(4), rs.getLong(5)))
                .optional().orElseThrow(() -> ApiException.notFound("Payroll exception"));
        RunView run = locked(companyId, row.runId(), null);
        if (!"CALCULATED".equals(run.status()) || row.calcVersion() != run.calculationVersion()) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only exceptions of a calculated run can be acknowledged");
        }
        if (!"WARNING".equals(row.severity())) {
            throw ApiException.rule("BLOCKING_EXCEPTION", "Blocking exceptions are fixed at the source and the run recalculated");
        }
        if (!"OPEN".equals(row.status())) {
            throw ApiException.conflict("INVALID_TRANSITION", "This exception is already " + row.status().toLowerCase());
        }
        if (row.version() != version) {
            throw ApiException.conflict("STALE_UPDATE", "The exception changed; reload and try again");
        }
        if (note == null || note.isBlank()) {
            throw ApiException.validation("note", "is required");
        }
        jdbc.sql("""
                update payflow.payroll_exceptions set status = 'ACKNOWLEDGED', resolved_at = now(), resolved_by = :u, resolution_note = :n,
                    version = version + 1
                where company_id = :c and id = :id
                """).param("u", principal.userId()).param("n", note.trim()).param("c", companyId).param("id", exceptionId).update();
        audit.record("PAYROLL_EXCEPTION_ACKNOWLEDGED", "PAYROLL_RUN", row.runId(), null,
                Map.of("exceptionId", exceptionId.toString(), "note", note.trim()));
        return exceptions(companyId, row.runId(), null).stream().filter(x -> x.id().equals(exceptionId)).findFirst().orElseThrow();
    }

    @Transactional
    public RunView submit(AuthPrincipal principal, UUID id, long version) {
        UUID companyId = principal.companyId();
        RunView run = locked(companyId, id, version);
        if (!"CALCULATED".equals(run.status())) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only calculated runs can be submitted");
        }
        int blocking = jdbc.sql("""
                select count(*) from payflow.payroll_exceptions where company_id = :c and run_id = :r and calculation_version = :v
                  and severity = 'BLOCKING' and status = 'OPEN'
                """).param("c", companyId).param("r", id).param("v", run.calculationVersion()).query(Integer.class).single();
        if (blocking > 0) {
            throw ApiException.rule("BLOCKING_EXCEPTIONS", blocking + " blocking exception(s) must be fixed and the run recalculated");
        }
        if (run.openWarningCount() > 0) {
            throw ApiException.rule("WARNINGS_NOT_ACKNOWLEDGED", run.openWarningCount() + " warning(s) still need a note");
        }
        if (run.employeeCount() == 0) {
            throw ApiException.rule("NO_EMPLOYEES", "The run has no employees");
        }
        PeriodView period = periods.get(companyId, run.periodId());
        if (!"LOCKED".equals(period.status()) || period.lockedAt() == null || period.lockedAt().isAfter(run.calculatedAt())) {
            throw ApiException.conflict("RUN_STALE", "The period was unlocked after calculation; recalculate first");
        }
        List<String> stale = jdbc.sql("""
                select distinct e.employee_code from payflow.payroll_results res
                join payflow.employees e on e.company_id = res.company_id and e.id = res.employee_id
                where res.company_id = :c and res.run_id = :r and res.is_current and (
                    e.updated_at > :at
                    or exists (select 1 from payflow.salary_assignments a where a.company_id = e.company_id and a.employee_id = e.id
                               and a.updated_at > :at)
                    or exists (select 1 from payflow.employee_bank_accounts b where b.company_id = e.company_id and b.employee_id = e.id
                               and b.updated_at > :at))
                order by 1 limit 10
                """).param("c", companyId).param("r", id).param("at", run.calculatedAt()).query(String.class).list();
        java.util.Set<UUID> eligible = calculator.eligibleIds(companyId, period);
        java.util.Set<UUID> included = new java.util.HashSet<>(jdbc.sql("""
                select employee_id from payflow.payroll_results where company_id = :c and run_id = :r and is_current
                """).param("c", companyId).param("r", id).query(UUID.class).list());
        if (!eligible.equals(included)) {
            throw ApiException.conflict("RUN_STALE", "The people on payroll changed after calculation; recalculate first");
        }
        if (!stale.isEmpty()) {
            throw ApiException.conflict("RUN_STALE", "Employee data changed after calculation (" + String.join(", ", stale)
                    + "); recalculate first");
        }
        transition(companyId, id, "SUBMITTED", "submitted_at = now(), submitted_by = :u", principal.userId(), null);
        event(companyId, id, run.calculationVersion(), "SUBMITTED", run.status(), "SUBMITTED", null, principal.userId());
        audit.record("PAYROLL_RUN_SUBMITTED", "PAYROLL_RUN", id);
        events.publishEvent(Notify.permission(companyId, "payroll_run:approve", principal.userId(), "PAYROLL_RUN_SUBMITTED",
                "Payroll waiting for approval", "Payroll " + run.periodCode() + " was submitted for approval.", "PAYROLL_RUN", id));
        return get(companyId, id);
    }

    @Transactional
    public RunView withdraw(AuthPrincipal principal, UUID id, long version) {
        UUID companyId = principal.companyId();
        RunView run = locked(companyId, id, version);
        if (!"SUBMITTED".equals(run.status())) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only submitted runs can be withdrawn");
        }
        transition(companyId, id, "CALCULATED", "submitted_at = null, submitted_by = null", principal.userId(), null);
        event(companyId, id, run.calculationVersion(), "WITHDRAWN", "SUBMITTED", "CALCULATED", null, principal.userId());
        audit.record("PAYROLL_RUN_WITHDRAWN", "PAYROLL_RUN", id);
        return get(companyId, id);
    }

    @Transactional
    public RunView decide(AuthPrincipal principal, UUID id, boolean approve, String comment, long version) {
        UUID companyId = principal.companyId();
        RunView run = locked(companyId, id, version);
        if (!"SUBMITTED".equals(run.status())) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only submitted runs can be approved or rejected");
        }
        PayrollSettingsView s = settings.byId(companyId, run.settingsVersionId()).orElse(null);
        boolean separation = s == null || s.separationOfDuties();
        boolean preparer = principal.userId().equals(run.createdBy()) || principal.userId().equals(run.calculatedBy())
                || principal.userId().equals(run.submittedBy());
        if (separation && preparer) {
            throw ApiException.forbidden("SEPARATION_OF_DUTIES", "Someone who prepared this run cannot approve or reject it");
        }
        String note = comment == null || comment.isBlank() ? null : comment.trim();
        if (approve) {
            transition(companyId, id, "APPROVED", "approved_at = now(), approved_by = :u", principal.userId(), null);
        } else {
            if (note == null) {
                throw ApiException.validation("comment", "is required when rejecting");
            }
            transition(companyId, id, "REJECTED", "notes = :n", principal.userId(), note);
        }
        event(companyId, id, run.calculationVersion(), approve ? "APPROVED" : "REJECTED", "SUBMITTED", approve ? "APPROVED" : "REJECTED",
                note, principal.userId());
        audit.record(approve ? "PAYROLL_RUN_APPROVED" : "PAYROLL_RUN_REJECTED", "PAYROLL_RUN", id, null,
                note == null ? Map.of() : Map.of("comment", note));
        events.publishEvent(Notify.users(companyId, java.util.stream.Stream.of(run.createdBy(), run.calculatedBy(), run.submittedBy())
                .filter(java.util.Objects::nonNull).distinct().toList(), approve ? "PAYROLL_RUN_APPROVED" : "PAYROLL_RUN_REJECTED",
                approve ? "Payroll approved" : "Payroll sent back",
                "Payroll " + run.periodCode() + (approve ? " was approved and can be finalized." : " was sent back: " + comment), "PAYROLL_RUN", id));
        return get(companyId, id);
    }

    @Transactional
    public RunView finalizeRun(AuthPrincipal principal, UUID id, long version) {
        UUID companyId = principal.companyId();
        RunView run = locked(companyId, id, version);
        if (!"APPROVED".equals(run.status())) {
            throw ApiException.conflict("INVALID_TRANSITION", "Only approved runs can be finalized");
        }
        periods.lockedForUpdate(companyId, run.periodId());
        jdbc.sql("""
                update payflow.payroll_periods set status = 'FINALIZED', finalized_at = now(), version = version + 1
                where company_id = :c and id = :p
                """).param("c", companyId).param("p", run.periodId()).update();
        transition(companyId, id, "FINALIZED", "finalized_at = now(), finalized_by = :u", principal.userId(), null);
        event(companyId, id, run.calculationVersion(), "FINALIZED", "APPROVED", "FINALIZED", null, principal.userId());
        audit.record("PAYROLL_RUN_FINALIZED", "PAYROLL_RUN", id, null,
                Map.of("net", run.totalNet().toPlainString(), "employees", run.employeeCount()));
        PayrollSettingsView s = settings.byId(companyId, run.settingsVersionId()).orElse(null);
        events.publishEvent(new PayrollRunFinalized(companyId, id, run.periodId(), principal.userId(),
                s == null ? "FINALIZATION" : s.publishPayslipsOn()));
        return get(companyId, id);
    }

    @Transactional
    public RunView voidRun(AuthPrincipal principal, UUID id, String reason, long version) {
        UUID companyId = principal.companyId();
        RunView run = locked(companyId, id, version);
        if (!Set.of("DRAFT", "CALCULATED", "REJECTED").contains(run.status())) {
            throw ApiException.conflict("INVALID_TRANSITION", "A " + run.status().toLowerCase() + " run cannot be voided");
        }
        if (reason == null || reason.isBlank()) {
            throw ApiException.validation("reason", "is required");
        }
        jdbc.sql("""
                update payflow.payroll_runs set status = 'VOID', voided_at = now(), voided_by = :u, void_reason = :r, version = version + 1
                where company_id = :c and id = :id
                """).param("u", principal.userId()).param("r", reason.trim()).param("c", companyId).param("id", id).update();
        event(companyId, id, run.calculationVersion(), "VOIDED", run.status(), "VOID", reason.trim(), principal.userId());
        audit.record("PAYROLL_RUN_VOIDED", "PAYROLL_RUN", id, null, Map.of("reason", reason.trim()));
        return get(companyId, id);
    }

    @Transactional(readOnly = true)
    public List<ResultSummary> results(UUID companyId, UUID runId) {
        get(companyId, runId);
        return jdbc.sql(RESULT_SELECT + " where res.company_id = :c and res.run_id = :r and res.is_current order by e.employee_code")
                .param("c", companyId).param("r", runId).query(this::summary).list();
    }

    @Transactional(readOnly = true)
    public ResultDetail result(UUID companyId, UUID runId, UUID employeeId) {
        record Row(ResultSummary summary, String snapshot) {
        }
        Row row = jdbc.sql(RESULT_SELECT + " where res.company_id = :c and res.run_id = :r and res.employee_id = :e and res.is_current")
                .param("c", companyId).param("r", runId).param("e", employeeId)
                .query((rs, n) -> new Row(summary(rs, n), rs.getString("snapshot"))).optional()
                .orElseThrow(() -> ApiException.notFound("Payroll result"));
        List<LineView> lines = jdbc.sql("""
                select line_type, component_code, component_name, amount, full_amount, formula from payflow.payroll_result_lines
                where company_id = :c and result_id = :id
                order by case line_type when 'EARNING' then 0 when 'DEDUCTION' then 1 else 2 end, sort_order
                """).param("c", companyId).param("id", row.summary().id())
                .query((rs, n) -> new LineView(rs.getString(1), rs.getString(2), rs.getString(3), rs.getBigDecimal(4), rs.getBigDecimal(5),
                        rs.getString(6)))
                .list();
        return new ResultDetail(row.summary(), lines, json.readValue(row.snapshot(), MAP), exceptions(companyId, runId, employeeId));
    }

    @Transactional(readOnly = true)
    public List<ExceptionView> exceptions(UUID companyId, UUID runId, UUID employeeId) {
        return jdbc.sql("""
                select x.*, e.first_name || ' ' || e.last_name as employee_name from payflow.payroll_exceptions x
                join payflow.payroll_runs r on r.company_id = x.company_id and r.id = x.run_id and r.calculation_version = x.calculation_version
                left join payflow.employees e on e.company_id = x.company_id and e.id = x.employee_id
                where x.company_id = :c and x.run_id = :r and (cast(:e as uuid) is null or x.employee_id = :e)
                order by case x.severity when 'BLOCKING' then 0 else 1 end, x.code, employee_name
                """).param("c", companyId).param("r", runId).param("e", employeeId)
                .query((rs, n) -> new ExceptionView(rs.getObject("id", UUID.class), rs.getObject("employee_id", UUID.class),
                        rs.getString("employee_name"), rs.getString("severity"), rs.getString("code"), rs.getString("message"),
                        rs.getString("status"), rs.getString("resolution_note"), rs.getObject("resolved_at", OffsetDateTime.class),
                        rs.getLong("version")))
                .list();
    }

    @Transactional(readOnly = true)
    public List<EventView> history(UUID companyId, UUID runId) {
        get(companyId, runId);
        return jdbc.sql("""
                select ev.action, ev.from_status, ev.to_status, ev.comment, u.full_name, ev.calculation_version, ev.created_at
                from payflow.payroll_run_events ev left join payflow.users u on u.id = ev.actor_user_id
                where ev.company_id = :c and ev.run_id = :r order by ev.created_at, ev.id
                """).param("c", companyId).param("r", runId)
                .query((rs, n) -> new EventView(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getInt(6), rs.getObject(7, OffsetDateTime.class)))
                .list();
    }

    @Transactional(readOnly = true)
    public List<DepartmentTotal> byDepartment(UUID companyId, UUID runId) {
        get(companyId, runId);
        return jdbc.sql("""
                select coalesce(nullif(snapshot -> 'employee' ->> 'department', ''), 'Unassigned') as dept, count(*), sum(gross_pay),
                       sum(total_deductions), sum(net_pay)
                from payflow.payroll_results where company_id = :c and run_id = :r and is_current group by 1 order by 1
                """).param("c", companyId).param("r", runId)
                .query((rs, n) -> new DepartmentTotal(rs.getString(1), rs.getInt(2), rs.getBigDecimal(3), rs.getBigDecimal(4),
                        rs.getBigDecimal(5)))
                .list();
    }

    private void transition(UUID companyId, UUID id, String status, String extra, UUID actor, String note) {
        var spec = jdbc.sql("update payflow.payroll_runs set status = :s, " + extra + ", version = version + 1 where company_id = :c and id = :id")
                .param("s", status).param("c", companyId).param("id", id);
        if (extra.contains(":u")) {
            spec = spec.param("u", actor);
        }
        if (extra.contains(":n")) {
            spec = spec.param("n", note);
        }
        spec.update();
    }

    private RunView locked(UUID companyId, UUID id, Long version) {
        jdbc.sql("select 1 from payflow.payroll_runs where company_id = :c and id = :id for update").param("c", companyId).param("id", id)
                .query(Integer.class).optional().orElseThrow(() -> ApiException.notFound("Payroll run"));
        RunView run = get(companyId, id);
        if (version != null && run.version() != version) {
            throw ApiException.conflict("STALE_UPDATE", "The payroll run changed; reload and try again");
        }
        return run;
    }

    private PayrollSettingsView settings(UUID companyId, PeriodView period) {
        return settings.effectiveOn(companyId, period.periodStart())
                .orElseThrow(() -> ApiException.rule("PAYROLL_SETTINGS_MISSING", "No payroll settings cover " + period.periodStart()));
    }

    private void event(UUID companyId, UUID runId, int calcVersion, String action, String from, String to, String comment, UUID actor) {
        jdbc.sql("""
                insert into payflow.payroll_run_events (company_id, run_id, calculation_version, action, from_status, to_status, comment,
                    actor_user_id)
                values (:c, :r, :v, :a, :f, :t, :m, :u)
                """).param("c", companyId).param("r", runId).param("v", calcVersion).param("a", action).param("f", from).param("t", to)
                .param("m", comment).param("u", actor).update();
    }

    private ResultSummary summary(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new ResultSummary(rs.getObject("id", UUID.class), rs.getObject("employee_id", UUID.class), rs.getString("employee_code"),
                rs.getString("employee_name"), rs.getString("department"), rs.getBigDecimal("gross_pay"), rs.getBigDecimal("total_deductions"),
                rs.getBigDecimal("employer_contributions"), rs.getBigDecimal("net_pay"), rs.getBigDecimal("rounding_adjustment"),
                rs.getBigDecimal("denominator_days"), rs.getBigDecimal("employed_days"), rs.getBigDecimal("lop_days"),
                rs.getBigDecimal("payable_days"));
    }

    private RunView map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new RunView(rs.getObject("id", UUID.class), rs.getObject("period_id", UUID.class), rs.getString("period_code"),
                rs.getObject("period_start", LocalDate.class), rs.getObject("period_end", LocalDate.class), rs.getInt("run_number"),
                rs.getString("run_type"), rs.getString("status"), rs.getInt("calculation_version"),
                rs.getObject("settings_version_id", UUID.class), rs.getString("currency"),
                rs.getInt("employee_count"), rs.getBigDecimal("total_gross"), rs.getBigDecimal("total_deductions"),
                rs.getBigDecimal("total_employer_contributions"), rs.getBigDecimal("total_rounding"), rs.getBigDecimal("total_net"),
                rs.getInt("blocking_exception_count"), rs.getInt("warning_exception_count"), rs.getInt("open_warnings"),
                rs.getObject("created_by", UUID.class), rs.getObject("calculated_by", UUID.class), rs.getObject("submitted_by", UUID.class),
                rs.getObject("approved_by", UUID.class), rs.getObject("calculated_at", OffsetDateTime.class),
                rs.getObject("submitted_at", OffsetDateTime.class), rs.getObject("approved_at", OffsetDateTime.class),
                rs.getObject("finalized_at", OffsetDateTime.class), rs.getString("void_reason"),
                rs.getObject("created_at", OffsetDateTime.class), rs.getLong("version"));
    }
}
