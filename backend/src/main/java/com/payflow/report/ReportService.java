package com.payflow.report;

import com.payflow.audit.AuditService;
import com.payflow.leave.LeaveLedger;
import com.payflow.shared.error.ApiException;
import com.payflow.shared.security.AuthPrincipal;
import com.payflow.shared.time.CompanyClock;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
public class ReportService {

    public record Definition(String code, String name, String description, List<String> audiences, List<String> parameters) {
    }

    public record JobView(UUID id, String reportType, String name, String audience, String format, Map<String, String> parameters, String status,
            Integer rowCount, OffsetDateTime createdAt) {
    }

    public record Download(String fileName, String contentType, byte[] content) {
    }

    private record Spec(Definition definition, BiFunction<Context, Map<String, String>, ReportTable> generator) {
    }

    private record Context(UUID companyId, AuthPrincipal principal, String audience) {
    }

    private static final Map<String, String> AUDIENCE_PERMISSION = Map.of("ADMIN", "report:admin", "HR", "report:hr", "PAYROLL", "report:payroll",
            "FINANCE", "report:finance", "TEAM", "report:team");
    private static final List<String> ALL_AUDIENCES = List.of("ADMIN", "HR", "PAYROLL", "FINANCE", "TEAM");
    private static final String EMP_NAME = "e.first_name || ' ' || e.last_name";

    private final JdbcClient jdbc;
    private final ReportWriter writer;
    private final LeaveLedger ledger;
    private final CompanyClock clock;
    private final AuditService audit;
    private final JsonMapper json;
    private final Map<String, Spec> catalogue = new LinkedHashMap<>();

    public ReportService(JdbcClient jdbc, ReportWriter writer, LeaveLedger ledger, CompanyClock clock, AuditService audit, JsonMapper json) {
        this.jdbc = jdbc;
        this.writer = writer;
        this.ledger = ledger;
        this.clock = clock;
        this.audit = audit;
        this.json = json;
        add("HEADCOUNT", "Headcount", "Active people by department and location", List.of("ADMIN", "HR"), List.of(), this::headcount);
        add("EMPLOYEE_MASTER", "Employee master", "Everyone on record with job details", List.of("ADMIN", "HR"), List.of(), this::employeeMaster);
        add("JOINERS_LEAVERS", "Joiners and leavers", "People who joined or left in a date range", List.of("ADMIN", "HR"), List.of("from", "to"),
                this::joinersLeavers);
        add("LEAVE_BALANCES", "Leave balances", "Balance by leave type for a year", List.of("HR"), List.of("year"), this::leaveBalances);
        add("LEAVE_TAKEN", "Leave taken", "Approved leave in a date range", List.of("HR", "TEAM"), List.of("from", "to"), this::leaveTaken);
        add("ATTENDANCE_SUMMARY", "Attendance summary", "Days by attendance status in a date range", List.of("HR", "TEAM"), List.of("from", "to"),
                this::attendanceSummary);
        add("TEAM_HEADCOUNT", "Team headcount", "Your direct reports", List.of("TEAM"), List.of(), this::teamHeadcount);
        add("PAYROLL_REGISTER", "Payroll register", "Pay by employee for a payroll run", List.of("PAYROLL", "FINANCE"), List.of("runId"),
                this::payrollRegister);
        add("COMPONENT_SUMMARY", "Component summary", "Totals by pay component for a run", List.of("PAYROLL", "FINANCE"), List.of("runId"),
                this::componentSummary);
        add("DEPARTMENT_COST", "Department cost", "Gross, employer cost and net by department", List.of("PAYROLL", "FINANCE"), List.of("runId"),
                this::departmentCost);
        add("PAYROLL_VARIANCE", "Variance vs previous period", "Net pay change against the previous finalized run", List.of("PAYROLL"),
                List.of("runId"), this::variance);
        add("PAYROLL_EXCEPTIONS", "Payroll exceptions", "Current exceptions of a run", List.of("PAYROLL"), List.of("runId"), this::exceptions);
        add("PAYROLL_LIABILITY", "Payroll liability", "What the company owes for a run", List.of("FINANCE"), List.of("runId"), this::liability);
        add("PAYMENT_STATUS", "Payment status", "Latest payment attempt for each employee", List.of("FINANCE"), List.of("batchId"),
                this::paymentStatus);
        add("BANK_RECONCILIATION", "Bank reconciliation", "Every payment attempt with its bank reference", List.of("FINANCE"), List.of("batchId"),
                this::bankReconciliation);
    }

    private void add(String code, String name, String description, List<String> audiences, List<String> params,
            BiFunction<Context, Map<String, String>, ReportTable> generator) {
        catalogue.put(code, new Spec(new Definition(code, name, description, audiences, params), generator));
    }

    public List<Definition> available(AuthPrincipal principal) {
        return catalogue.values().stream().map(Spec::definition)
                .filter(d -> d.audiences().stream().anyMatch(a -> principal.has(AUDIENCE_PERMISSION.get(a)))).toList();
    }

    @Transactional
    public JobView generate(AuthPrincipal principal, String type, String format, String requestedAudience, Map<String, String> parameters) {
        Spec spec = catalogue.get(type);
        if (spec == null) {
            throw ApiException.notFound("Report");
        }
        if (!Set.of("CSV", "XLSX", "PDF").contains(format)) {
            throw ApiException.validation("format", "must be CSV, XLSX or PDF");
        }
        String audience = audience(principal, spec.definition(), requestedAudience);
        Map<String, String> params = new LinkedHashMap<>();
        for (String p : spec.definition().parameters()) {
            String v = parameters == null ? null : parameters.get(p);
            if (v == null || v.isBlank()) {
                throw ApiException.validation("parameters." + p, "is required");
            }
            params.put(p, v.trim());
        }
        UUID companyId = principal.companyId();
        ReportTable table = spec.generator().apply(new Context(companyId, principal, audience), params);
        UUID id = jdbc.sql("""
                insert into payflow.report_jobs (company_id, report_type, audience, format, parameters, status, row_count, requested_by, completed_at)
                values (:c, :type, :a, :f, cast(:p as jsonb), 'COMPLETED', :rows, :u, now()) returning id
                """).param("c", companyId).param("type", type).param("a", audience).param("f", format).param("p", json.writeValueAsString(params))
                .param("rows", table.dataRows()).param("u", principal.userId()).query(UUID.class).single();
        audit.record("REPORT_GENERATED", "REPORT_JOB", id, null, Map.of("type", type, "format", format, "rows", table.dataRows()));
        return job(companyId, principal.userId(), id);
    }

    @Transactional(readOnly = true)
    public List<JobView> mine(AuthPrincipal principal) {
        return jdbc.sql("""
                select * from payflow.report_jobs where company_id = :c and requested_by = :u order by created_at desc limit 100
                """).param("c", principal.companyId()).param("u", principal.userId()).query(this::mapJob).list().stream()
                .filter(j -> principal.has(AUDIENCE_PERMISSION.get(j.audience()))).toList();
    }

    @Transactional
    public Download download(AuthPrincipal principal, UUID id) {
        JobView job = job(principal.companyId(), principal.userId(), id);
        if (!principal.has(AUDIENCE_PERMISSION.get(job.audience()))) {
            throw ApiException.notFound("Report");
        }
        Spec spec = catalogue.get(job.reportType());
        if (spec == null) {
            throw ApiException.notFound("Report");
        }
        UUID companyId = principal.companyId();
        ReportTable generated = spec.generator().apply(new Context(companyId, principal, job.audience()), job.parameters());
        String stamp = OffsetDateTime.now(clock.zone(companyId)).withNano(0).toLocalDateTime().toString().replace('T', ' ');
        ReportTable table = new ReportTable(generated.title(), generated.subtitle() + " · generated " + stamp, generated.columns(),
                generated.rows(), generated.dataRows());
        ReportWriter.Output out = writer.write(table, job.format());
        audit.record("REPORT_DOWNLOADED", "REPORT_JOB", id, null, Map.of("type", job.reportType(), "rows", table.dataRows()));
        return new Download(job.reportType().toLowerCase().replace('_', '-') + "-" + clock.today(companyId) + "." + out.extension(),
                out.contentType(), out.content());
    }

    private JobView job(UUID companyId, UUID userId, UUID id) {
        return jdbc.sql("select * from payflow.report_jobs where company_id = :c and requested_by = :u and id = :id").param("c", companyId)
                .param("u", userId).param("id", id).query(this::mapJob).optional().orElseThrow(() -> ApiException.notFound("Report"));
    }

    private String audience(AuthPrincipal principal, Definition d, String requested) {
        if (requested != null) {
            if (!ALL_AUDIENCES.contains(requested) || !d.audiences().contains(requested) || !principal.has(AUDIENCE_PERMISSION.get(requested))) {
                throw ApiException.forbidden("REPORT_FORBIDDEN", "You cannot run this report for that audience");
            }
            return requested;
        }
        return d.audiences().stream().filter(a -> principal.has(AUDIENCE_PERMISSION.get(a))).findFirst()
                .orElseThrow(() -> ApiException.forbidden("REPORT_FORBIDDEN", "You cannot run this report"));
    }

    private String scope(Context ctx) {
        if (!"TEAM".equals(ctx.audience())) {
            return "";
        }
        if (ctx.principal().employeeId() == null) {
            return " and false";
        }
        return """
                 and e.id in (with recursive team as (
                    select id from payflow.employees where company_id = :c and reporting_manager_id = cast(:mgr as uuid)
                    union select e2.id from payflow.employees e2 join team t on e2.reporting_manager_id = t.id where e2.company_id = :c)
                  select id from team)""";
    }

    private ReportTable headcount(Context ctx, Map<String, String> p) {
        List<List<Object>> rows = jdbc.sql("""
                select coalesce(d.name, 'No department'), coalesce(l.name, 'No location'),
                       count(*) filter (where e.employment_status = 'ACTIVE'),
                       count(*) filter (where e.employment_status = 'NOTICE_PERIOD'),
                       count(*)
                from payflow.employees e
                left join payflow.departments d on d.company_id = e.company_id and d.id = e.department_id
                left join payflow.locations l on l.company_id = e.company_id and l.id = e.location_id
                where e.company_id = :c and e.employment_status in ('ACTIVE', 'ON_LEAVE', 'NOTICE_PERIOD')
                group by 1, 2 order by 1, 2
                """).param("c", ctx.companyId()).query((rs, n) -> List.<Object>of(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getLong(4),
                rs.getLong(5))).list();
        return new ReportTable("Headcount", "As of " + clock.today(ctx.companyId()), List.of("Department", "Location", "Active", "On notice", "Total"),
                rows);
    }

    private ReportTable employeeMaster(Context ctx, Map<String, String> p) {
        List<List<Object>> rows = jdbc.sql("select e.employee_code, " + EMP_NAME + """
                , e.email, coalesce(d.name, ''), coalesce(g.title, ''), coalesce(l.name, ''), e.employment_type, e.employment_status, e.hire_date,
                       e.termination_date, coalesce(m.first_name || ' ' || m.last_name, '')
                from payflow.employees e
                left join payflow.departments d on d.company_id = e.company_id and d.id = e.department_id
                left join payflow.designations g on g.company_id = e.company_id and g.id = e.designation_id
                left join payflow.locations l on l.company_id = e.company_id and l.id = e.location_id
                left join payflow.employees m on m.company_id = e.company_id and m.id = e.reporting_manager_id
                where e.company_id = :c order by e.employee_code
                """).param("c", ctx.companyId()).query((rs, n) -> row(rs, 11)).list();
        return new ReportTable("Employee master", "As of " + clock.today(ctx.companyId()), List.of("Code", "Name", "Email", "Department",
                "Designation", "Location", "Type", "Status", "Hire date", "Exit date", "Manager"), rows);
    }

    private ReportTable joinersLeavers(Context ctx, Map<String, String> p) {
        LocalDate[] range = range(p);
        List<List<Object>> rows = jdbc.sql("select case when e.hire_date between :f and :t then 'JOINED' else 'LEFT' end, e.employee_code, "
                + EMP_NAME + """
                , coalesce(d.name, ''), case when e.hire_date between :f and :t then e.hire_date else e.termination_date end, coalesce(e.termination_reason, '')
                from payflow.employees e left join payflow.departments d on d.company_id = e.company_id and d.id = e.department_id
                where e.company_id = :c and (e.hire_date between :f and :t or e.termination_date between :f and :t)
                order by 5, 2
                """).param("c", ctx.companyId()).param("f", range[0]).param("t", range[1]).query((rs, n) -> row(rs, 6)).list();
        return new ReportTable("Joiners and leavers", range[0] + " to " + range[1], List.of("Movement", "Code", "Name", "Department", "Date",
                "Exit reason"), rows);
    }

    private ReportTable leaveBalances(Context ctx, Map<String, String> p) {
        int year;
        try {
            year = Integer.parseInt(p.get("year"));
        } catch (NumberFormatException e) {
            throw ApiException.validation("parameters.year", "must be a year");
        }
        if (year < 2000 || year > 2100) {
            throw ApiException.validation("parameters.year", "must be a year");
        }
        LocalDate today = clock.today(ctx.companyId());
        record Emp(UUID id, String code, String name, LocalDate hire) {
        }
        List<Emp> emps = jdbc.sql("select e.id, e.employee_code, " + EMP_NAME + """
                , e.hire_date from payflow.employees e
                where e.company_id = :c and e.employment_status in ('ACTIVE', 'ON_LEAVE', 'NOTICE_PERIOD') order by e.employee_code
                """).param("c", ctx.companyId())
                .query((rs, n) -> new Emp(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, LocalDate.class))).list();
        List<List<Object>> rows = new ArrayList<>();
        for (Emp e : emps) {
            for (LeaveLedger.Balance b : ledger.balances(ctx.companyId(), e.id(), e.hire(), year, today)) {
                if (b.unlimited()) {
                    continue;
                }
                rows.add(List.of(e.code(), e.name(), b.name(), b.opening().add(b.accrued()).add(b.carriedForward()).add(b.adjusted()), b.consumed(),
                        b.reserved(), b.available()));
            }
        }
        return new ReportTable("Leave balances", "Year " + year, List.of("Code", "Name", "Leave type", "Credited", "Taken", "Pending", "Available"),
                rows);
    }

    private ReportTable leaveTaken(Context ctx, Map<String, String> p) {
        LocalDate[] range = range(p);
        List<List<Object>> rows = jdbc.sql("select e.employee_code, " + EMP_NAME + """
                , t.name, r.start_date, r.end_date, r.duration, r.days
                from payflow.leave_requests r
                join payflow.employees e on e.company_id = r.company_id and e.id = r.employee_id
                join payflow.leave_types t on t.company_id = r.company_id and t.id = r.leave_type_id
                where r.company_id = :c and r.status = 'APPROVED' and r.start_date <= :t and r.end_date >= :f
                """ + scope(ctx) + " order by r.start_date, e.employee_code").param("c", ctx.companyId()).param("mgr", ctx.principal().employeeId()).param("f", range[0]).param("t", range[1])
                .query((rs, n) -> row(rs, 7)).list();
        return new ReportTable("Leave taken", range[0] + " to " + range[1], List.of("Code", "Name", "Leave type", "From", "To", "Duration", "Days"),
                rows);
    }

    private ReportTable attendanceSummary(Context ctx, Map<String, String> p) {
        LocalDate[] range = range(p);
        List<List<Object>> rows = jdbc.sql("select e.employee_code, " + EMP_NAME + """
                , count(a.*) filter (where a.status = 'PRESENT'), count(a.*) filter (where a.status = 'HALF_DAY'),
                       count(a.*) filter (where a.status = 'ON_LEAVE'), count(a.*) filter (where a.status = 'ABSENT'),
                       coalesce(sum(a.worked_minutes), 0) / 60, coalesce(sum(a.overtime_minutes), 0) / 60
                from payflow.employees e
                left join payflow.attendance_records a on a.company_id = e.company_id and a.employee_id = e.id and a.work_date between :f and :t
                where e.company_id = :c and e.employment_status <> 'PENDING_REVIEW' and e.hire_date <= :t
                  and (e.termination_date is null or e.termination_date >= :f)
                """ + scope(ctx) + " group by e.id order by e.employee_code").param("c", ctx.companyId()).param("mgr", ctx.principal().employeeId()).param("f", range[0]).param("t", range[1])
                .query((rs, n) -> row(rs, 8)).list();
        return new ReportTable("Attendance summary", range[0] + " to " + range[1], List.of("Code", "Name", "Present", "Half days", "On leave",
                "Absent", "Hours worked", "Overtime hours"), rows);
    }

    private ReportTable teamHeadcount(Context ctx, Map<String, String> p) {
        List<List<Object>> rows = jdbc.sql("select e.employee_code, " + EMP_NAME + """
                , coalesce(g.title, ''), e.employment_status, e.hire_date
                from payflow.employees e left join payflow.designations g on g.company_id = e.company_id and g.id = e.designation_id
                where e.company_id = :c and e.employment_status in ('ACTIVE', 'ON_LEAVE', 'NOTICE_PERIOD')
                """ + scope(ctx) + " order by e.employee_code").param("c", ctx.companyId()).param("mgr", ctx.principal().employeeId()).query((rs, n) -> row(rs, 5)).list();
        return new ReportTable("Team headcount", "As of " + clock.today(ctx.companyId()), List.of("Code", "Name", "Designation", "Status",
                "Hire date"), rows);
    }

    private ReportTable payrollRegister(Context ctx, Map<String, String> p) {
        String run = runLabel(ctx, uuid(p, "runId"));
        List<List<Object>> rows = jdbc.sql("select e.employee_code, " + EMP_NAME + """
                , coalesce(d.name, ''), r.payable_days, r.lop_days, r.gross_pay, r.total_deductions, r.employer_contributions, r.net_pay
                from payflow.payroll_results r
                join payflow.employees e on e.company_id = r.company_id and e.id = r.employee_id
                left join payflow.departments d on d.company_id = e.company_id and d.id = e.department_id
                where r.company_id = :c and r.run_id = :r and r.is_current order by e.employee_code
                """).param("c", ctx.companyId()).param("r", uuid(p, "runId")).query((rs, n) -> row(rs, 9)).list();
        return new ReportTable("Payroll register", run, List.of("Code", "Name", "Department", "Payable days", "LOP days", "Gross", "Deductions",
                "Employer contributions", "Net pay"), rows).withTotals(total(rows, 5));
    }

    private ReportTable componentSummary(Context ctx, Map<String, String> p) {
        String run = runLabel(ctx, uuid(p, "runId"));
        List<List<Object>> rows = jdbc.sql("""
                select l.line_type, l.component_code, l.component_name, count(distinct l.employee_id), sum(l.amount)
                from payflow.payroll_result_lines l
                join payflow.payroll_results r on r.company_id = l.company_id and r.id = l.result_id
                where r.company_id = :c and r.run_id = :r and r.is_current
                group by 1, 2, 3 order by case l.line_type when 'EARNING' then 1 when 'DEDUCTION' then 2 else 3 end, 2
                """).param("c", ctx.companyId()).param("r", uuid(p, "runId")).query((rs, n) -> row(rs, 5)).list();
        return new ReportTable("Component summary", run, List.of("Type", "Code", "Component", "Employees", "Amount"), rows);
    }

    private ReportTable departmentCost(Context ctx, Map<String, String> p) {
        String run = runLabel(ctx, uuid(p, "runId"));
        List<List<Object>> rows = jdbc.sql("""
                select coalesce(d.name, 'No department'), count(*), sum(r.gross_pay), sum(r.employer_contributions),
                       sum(r.gross_pay + r.employer_contributions), sum(r.net_pay)
                from payflow.payroll_results r
                join payflow.employees e on e.company_id = r.company_id and e.id = r.employee_id
                left join payflow.departments d on d.company_id = e.company_id and d.id = e.department_id
                where r.company_id = :c and r.run_id = :r and r.is_current group by 1 order by 1
                """).param("c", ctx.companyId()).param("r", uuid(p, "runId")).query((rs, n) -> row(rs, 6)).list();
        return new ReportTable("Department cost", run, List.of("Department", "Employees", "Gross", "Employer contributions", "Total cost",
                "Net pay"), rows).withTotals(total(rows, 2));
    }

    private ReportTable variance(Context ctx, Map<String, String> p) {
        UUID runId = uuid(p, "runId");
        String run = runLabel(ctx, runId);
        UUID previous = jdbc.sql("""
                select pr.id from payflow.payroll_runs r
                join payflow.payroll_periods cp on cp.company_id = r.company_id and cp.id = r.period_id
                join payflow.payroll_runs pr on pr.company_id = r.company_id and pr.status = 'FINALIZED'
                join payflow.payroll_periods pp on pp.company_id = pr.company_id and pp.id = pr.period_id and pp.period_start < cp.period_start
                where r.company_id = :c and r.id = :r order by pp.period_start desc limit 1
                """).param("c", ctx.companyId()).param("r", runId).query(UUID.class).optional().orElse(null);
        List<List<Object>> rows = jdbc.sql("select coalesce(e.employee_code, ''), " + EMP_NAME + """
                , coalesce(o.net_pay, 0), coalesce(n.net_pay, 0), coalesce(n.net_pay, 0) - coalesce(o.net_pay, 0),
                       case when o.net_pay is null then 'NEW' when n.net_pay is null then 'NOT PAID' when o.net_pay = 0 then ''
                            else round((n.net_pay - o.net_pay) * 100 / o.net_pay, 1)::text || '%' end
                from (select * from payflow.payroll_results where company_id = :c and run_id = :r and is_current) n
                full join (select * from payflow.payroll_results where company_id = :c and run_id = cast(:p as uuid) and is_current) o
                  on o.employee_id = n.employee_id
                join payflow.employees e on e.company_id = :c and e.id = coalesce(n.employee_id, o.employee_id)
                order by abs(coalesce(n.net_pay, 0) - coalesce(o.net_pay, 0)) desc, 1
                """).param("c", ctx.companyId()).param("r", runId).param("p", previous).query((rs, n) -> row(rs, 6)).list();
        return new ReportTable("Variance vs previous period", run + (previous == null ? " (no earlier finalized run)" : ""),
                List.of("Code", "Name", "Previous net", "Current net", "Change", "Change %"), rows);
    }

    private ReportTable exceptions(Context ctx, Map<String, String> p) {
        String run = runLabel(ctx, uuid(p, "runId"));
        List<List<Object>> rows = jdbc.sql("select x.severity, x.code, coalesce(e.employee_code, ''), coalesce(" + EMP_NAME + """
                , ''), x.message, x.status, coalesce(x.resolution_note, '')
                from payflow.payroll_exceptions x
                join payflow.payroll_runs r on r.company_id = x.company_id and r.id = x.run_id and r.calculation_version = x.calculation_version
                left join payflow.employees e on e.company_id = x.company_id and e.id = x.employee_id
                where x.company_id = :c and x.run_id = :r order by x.severity, x.code, 3
                """).param("c", ctx.companyId()).param("r", uuid(p, "runId")).query((rs, n) -> row(rs, 7)).list();
        return new ReportTable("Payroll exceptions", run, List.of("Severity", "Code", "Employee code", "Employee", "Message", "Status", "Note"), rows);
    }

    private ReportTable liability(Context ctx, Map<String, String> p) {
        UUID runId = uuid(p, "runId");
        String run = runLabel(ctx, runId);
        List<List<Object>> rows = new ArrayList<>(jdbc.sql("""
                select 'Net pay to employees', '', count(*), sum(net_pay) from payflow.payroll_results where company_id = :c and run_id = :r and is_current
                """).param("c", ctx.companyId()).param("r", runId).query((rs, n) -> row(rs, 4)).list());
        rows.addAll(jdbc.sql("""
                select case l.line_type when 'DEDUCTION' then 'Deductions to remit' else 'Employer contributions' end, l.component_name,
                       count(distinct l.employee_id), sum(l.amount)
                from payflow.payroll_result_lines l join payflow.payroll_results r on r.company_id = l.company_id and r.id = l.result_id
                where r.company_id = :c and r.run_id = :r and r.is_current and l.line_type in ('DEDUCTION', 'EMPLOYER_CONTRIBUTION')
                group by l.line_type, l.component_name order by l.line_type, l.component_name
                """).param("c", ctx.companyId()).param("r", runId).query((rs, n) -> row(rs, 4)).list());
        return new ReportTable("Payroll liability", run, List.of("Category", "Component", "Employees", "Amount"), rows).withTotals(total(rows, 3));
    }

    private ReportTable paymentStatus(Context ctx, Map<String, String> p) {
        UUID batchId = uuid(p, "batchId");
        String label = batchLabel(ctx.companyId(), batchId);
        List<List<Object>> rows = jdbc.sql("select e.employee_code, " + EMP_NAME + """
                , t.method, t.attempt_no, t.amount, t.status, coalesce(t.reference, ''), t.paid_at::date, coalesce(t.failure_reason, '')
                from payflow.payment_transactions t join payflow.employees e on e.company_id = t.company_id and e.id = t.employee_id
                where t.company_id = :c and t.batch_id = :b
                  and not exists (select 1 from payflow.payment_transactions y where y.company_id = t.company_id and y.previous_attempt_id = t.id)
                order by e.employee_code
                """).param("c", ctx.companyId()).param("b", batchId).query((rs, n) -> row(rs, 9)).list();
        return new ReportTable("Payment status", label, List.of("Code", "Name", "Method", "Attempt", "Amount", "Status", "Reference", "Paid on",
                "Failure reason"), rows);
    }

    private ReportTable bankReconciliation(Context ctx, Map<String, String> p) {
        UUID batchId = uuid(p, "batchId");
        String label = batchLabel(ctx.companyId(), batchId);
        List<List<Object>> rows = jdbc.sql("select t.id::text, e.employee_code, " + EMP_NAME + """
                , t.attempt_no, t.method, coalesce(t.bank_last4, ''), t.amount, t.status, coalesce(t.reference, ''), t.paid_at::date,
                       coalesce(t.failure_reason, '')
                from payflow.payment_transactions t join payflow.employees e on e.company_id = t.company_id and e.id = t.employee_id
                where t.company_id = :c and t.batch_id = :b order by e.employee_code, t.attempt_no
                """).param("c", ctx.companyId()).param("b", batchId).query((rs, n) -> row(rs, 11)).list();
        return new ReportTable("Bank reconciliation", label, List.of("Transaction", "Code", "Name", "Attempt", "Method", "Account last 4", "Amount",
                "Status", "Reference", "Paid on", "Failure reason"), rows);
    }

    private String runLabel(Context ctx, UUID runId) {
        record Run(String period, int number, String status, String currency) {
        }
        Run run = jdbc.sql("""
                select p.name, r.run_number, r.status, r.currency from payflow.payroll_runs r
                join payflow.payroll_periods p on p.company_id = r.company_id and p.id = r.period_id where r.company_id = :c and r.id = :r
                """).param("c", ctx.companyId()).param("r", runId).query((rs, n) -> new Run(rs.getString(1), rs.getInt(2), rs.getString(3), rs.getString(4)))
                .optional().orElseThrow(() -> ApiException.validation("parameters.runId", "is not a payroll run of this company"));
        if ("FINANCE".equals(ctx.audience()) && !"FINALIZED".equals(run.status())) {
            throw ApiException.rule("RUN_NOT_FINALIZED", "Finance reports use finalized payroll only");
        }
        return run.period() + " · run " + run.number() + " · " + run.currency() + " · "
                + ("FINALIZED".equals(run.status()) ? "final" : run.status() + " – not final");
    }

    private String batchLabel(UUID companyId, UUID batchId) {
        return jdbc.sql("""
                select p.name || ' · batch ' || b.status || ' · ' || b.currency from payflow.payment_batches b
                join payflow.payroll_runs r on r.company_id = b.company_id and r.id = b.run_id
                join payflow.payroll_periods p on p.company_id = r.company_id and p.id = r.period_id where b.company_id = :c and b.id = :b
                """).param("c", companyId).param("b", batchId).query(String.class).optional()
                .orElseThrow(() -> ApiException.validation("parameters.batchId", "is not a payment batch of this company"));
    }

    private static List<Object> total(List<List<Object>> rows, int firstSummed) {
        if (rows.isEmpty()) {
            return List.of();
        }
        int width = rows.get(0).size();
        List<Object> total = new ArrayList<>();
        for (int i = 0; i < width; i++) {
            if (i == 0) {
                total.add("Total");
            } else if (i < firstSummed) {
                total.add("");
            } else {
                final int col = i;
                total.add(rows.stream().map(r -> r.get(col)).filter(BigDecimal.class::isInstance).map(BigDecimal.class::cast)
                        .reduce(BigDecimal.ZERO, BigDecimal::add));
            }
        }
        return total;
    }

    private static LocalDate[] range(Map<String, String> p) {
        try {
            LocalDate from = LocalDate.parse(p.get("from"));
            LocalDate to = LocalDate.parse(p.get("to"));
            if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) > 366) {
                throw ApiException.validation("parameters.to", "must be on or after from and within a year of it");
            }
            return new LocalDate[] {from, to};
        } catch (DateTimeParseException e) {
            throw ApiException.validation("parameters", "from and to must be YYYY-MM-DD");
        }
    }

    private static UUID uuid(Map<String, String> p, String key) {
        try {
            return UUID.fromString(p.get(key));
        } catch (IllegalArgumentException e) {
            throw ApiException.validation("parameters." + key, "is not a valid id");
        }
    }

    private static List<Object> row(ResultSet rs, int width) throws SQLException {
        List<Object> values = new ArrayList<>(width);
        for (int i = 1; i <= width; i++) {
            Object v = rs.getObject(i);
            if (v instanceof java.sql.Date d) {
                v = d.toLocalDate();
            } else if (v instanceof BigDecimal d) {
                v = d.scale() > 2 ? d.setScale(2, RoundingMode.HALF_UP) : d;
            } else if (v instanceof Integer n) {
                v = n.longValue();
            }
            values.add(v == null ? "" : v);
        }
        return values;
    }

    private JobView mapJob(ResultSet rs, int n) throws SQLException {
        String type = rs.getString("report_type");
        Spec spec = catalogue.get(type);
        Map<String, String> params = json.readValue(rs.getString("parameters"), new tools.jackson.core.type.TypeReference<Map<String, String>>() {
        });
        return new JobView(rs.getObject("id", UUID.class), type, spec == null ? type : spec.definition().name(), rs.getString("audience"),
                rs.getString("format"), params, rs.getString("status"), (Integer) rs.getObject("row_count"),
                rs.getObject("created_at", OffsetDateTime.class));
    }
}
