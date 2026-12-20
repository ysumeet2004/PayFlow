package com.payflow.dashboard;

import com.payflow.leave.LeaveLedger;
import com.payflow.shared.security.AuthPrincipal;
import com.payflow.shared.time.CompanyClock;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DashboardService {

    public record Today(LocalDate date, String status, OffsetDateTime clockInAt, OffsetDateTime clockOutAt) {
    }

    public record BalanceTile(String code, String name, String color, BigDecimal available) {
    }

    public record LatestPayslip(UUID id, String period, LocalDate paymentDate, BigDecimal netPay, String currency) {
    }

    public record SelfDashboard(String firstName, Today today, List<BalanceTile> leave, LatestPayslip payslip, long pendingLeaveRequests,
            long pendingCorrections, long unreadNotifications, long unreadAnnouncements) {
    }

    public record TeamSection(long size, long onLeaveToday, long pendingLeaveApprovals, long pendingCorrections) {
    }

    public record DepartmentCount(String department, long count) {
    }

    public record PeopleSection(long active, long onNotice, long pendingReview, long joinersThisMonth, long leaversThisMonth, long upcomingJoiners,
            List<DepartmentCount> byDepartment) {
    }

    public record LeaveSection(long pendingWithHr, long onLeaveToday) {
    }

    public record PayrollSection(String periodCode, String periodStatus, LocalDate paymentDate, String runStatus, Integer employees,
            BigDecimal totalGross, BigDecimal totalNet, String currency, long blockingExceptions, long openWarnings, long pendingInputs) {
    }

    public record FinanceSection(long runsAwaitingApproval, long openBatches, long failedPayments, String lastFinalizedPeriod,
            BigDecimal lastNetPay, BigDecimal lastEmployerCost, String currency) {
    }

    public record AdminSection(long activeMembers, long pendingInvitations, long departments, long locations) {
    }

    private static final String TEAM = """
            with recursive team as (
                select id from payflow.employees where company_id = :c and reporting_manager_id = :m
                union select e2.id from payflow.employees e2 join team t on e2.reporting_manager_id = t.id where e2.company_id = :c)
            """;

    private final JdbcClient jdbc;
    private final LeaveLedger ledger;
    private final CompanyClock clock;

    public DashboardService(JdbcClient jdbc, LeaveLedger ledger, CompanyClock clock) {
        this.jdbc = jdbc;
        this.ledger = ledger;
        this.clock = clock;
    }

    @Transactional
    public SelfDashboard self(UUID companyId, UUID userId, UUID employeeId) {
        LocalDate today = clock.today(companyId);
        long unread = count("select count(*) from payflow.notifications where company_id = :c and user_id = :u and read_at is null",
                Map.of("c", companyId, "u", userId));
        if (employeeId == null) {
            return new SelfDashboard(null, null, List.of(), null, 0, 0, unread, 0);
        }
        record Emp(String firstName, LocalDate hire, UUID department) {
        }
        Emp emp = jdbc.sql("select first_name, hire_date, department_id from payflow.employees where company_id = :c and id = :e")
                .param("c", companyId).param("e", employeeId)
                .query((rs, n) -> new Emp(rs.getString(1), rs.getObject(2, LocalDate.class), rs.getObject(3, UUID.class))).single();
        Today todayRow = jdbc.sql("""
                select work_date, status, clock_in_at, clock_out_at from payflow.attendance_records where company_id = :c and employee_id = :e and work_date = :d
                """).param("c", companyId).param("e", employeeId).param("d", today)
                .query((rs, n) -> new Today(rs.getObject(1, LocalDate.class), rs.getString(2), rs.getObject(3, OffsetDateTime.class),
                        rs.getObject(4, OffsetDateTime.class))).optional().orElse(new Today(today, null, null, null));
        List<BalanceTile> leave = ledger.balances(companyId, employeeId, emp.hire(), today.getYear(), today).stream()
                .filter(b -> b.paid() && !b.unlimited()).map(b -> new BalanceTile(b.code(), b.name(), b.color(), b.available())).toList();
        LatestPayslip payslip = jdbc.sql("""
                select s.id, p.name, p.payment_date, r.net_pay, r.currency from payflow.payslips s
                join payflow.payroll_periods p on p.company_id = s.company_id and p.id = s.period_id
                join payflow.payroll_results r on r.company_id = s.company_id and r.id = s.result_id
                where s.company_id = :c and s.employee_id = :e and s.status = 'PUBLISHED' order by p.period_start desc limit 1
                """).param("c", companyId).param("e", employeeId)
                .query((rs, n) -> new LatestPayslip(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, LocalDate.class),
                        rs.getBigDecimal(4), rs.getString(5))).optional().orElse(null);
        Map<String, Object> p = Map.of("c", companyId, "e", employeeId);
        long pendingLeave = count("select count(*) from payflow.leave_requests where company_id = :c and employee_id = :e and status = 'PENDING'", p);
        long pendingCorrections = count("""
                select count(*) from payflow.attendance_corrections where company_id = :c and employee_id = :e and status = 'PENDING'
                """, p);
        long announcements = jdbc.sql("""
                select count(*) from payflow.announcements a where a.company_id = :c and a.status = 'PUBLISHED'
                  and (a.expires_at is null or a.expires_at > now()) and (a.audience_type = 'COMPANY' or a.department_id = cast(:d as uuid))
                  and not exists (select 1 from payflow.announcement_reads r where r.announcement_id = a.id and r.user_id = :u)
                """).param("c", companyId).param("d", emp.department()).param("u", userId).query(Long.class).single();
        return new SelfDashboard(emp.firstName(), todayRow, leave, payslip, pendingLeave, pendingCorrections, unread, announcements);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> company(AuthPrincipal principal) {
        UUID c = principal.companyId();
        LocalDate today = clock.today(c);
        LocalDate monthStart = today.withDayOfMonth(1);
        LocalDate monthEnd = today.withDayOfMonth(today.lengthOfMonth());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", today);
        if (principal.has("team:read") && principal.employeeId() != null) {
            Map<String, Object> p = Map.of("c", c, "m", principal.employeeId(), "d", today);
            out.put("team", new TeamSection(
                    count(TEAM + "select count(*) from payflow.employees e where e.company_id = :c and e.id in (select id from team)"
                            + " and e.employment_status in ('ACTIVE', 'ON_LEAVE', 'NOTICE_PERIOD')", p),
                    count(TEAM + """
                            select count(distinct r.employee_id) from payflow.leave_requests r where r.company_id = :c and r.status = 'APPROVED'
                              and :d between r.start_date and r.end_date and r.employee_id in (select id from team)
                            """, p),
                    count("select count(*) from payflow.leave_requests where company_id = :c and status = 'PENDING' and approver_employee_id = :m", p),
                    count("select count(*) from payflow.attendance_corrections where company_id = :c and status = 'PENDING' and approver_employee_id = :m",
                            p)));
        }
        if (principal.has("employee:read")) {
            Map<String, Object> p = Map.of("c", c, "f", monthStart, "t", monthEnd, "d", today);
            List<DepartmentCount> byDept = jdbc.sql("""
                    select coalesce(d.name, 'No department'), count(*) from payflow.employees e
                    left join payflow.departments d on d.company_id = e.company_id and d.id = e.department_id
                    where e.company_id = :c and e.employment_status in ('ACTIVE', 'ON_LEAVE', 'NOTICE_PERIOD') group by 1 order by 2 desc, 1 limit 8
                    """).param("c", c).query((rs, n) -> new DepartmentCount(rs.getString(1), rs.getLong(2))).list();
            out.put("people", new PeopleSection(
                    count("select count(*) from payflow.employees where company_id = :c and employment_status in ('ACTIVE', 'ON_LEAVE')", p),
                    count("select count(*) from payflow.employees where company_id = :c and employment_status = 'NOTICE_PERIOD'", p),
                    count("select count(*) from payflow.employees where company_id = :c and employment_status = 'PENDING_REVIEW'", p),
                    count("select count(*) from payflow.employees where company_id = :c and hire_date between :f and :t and employment_status <> 'PENDING_REVIEW'", p),
                    count("select count(*) from payflow.employees where company_id = :c and termination_date between :f and :t", p),
                    count("select count(*) from payflow.employees where company_id = :c and hire_date > :d and employment_status <> 'PENDING_REVIEW'", p),
                    byDept));
        }
        if (principal.has("leave:admin")) {
            Map<String, Object> p = Map.of("c", c, "d", today);
            out.put("leave", new LeaveSection(
                    count("select count(*) from payflow.leave_requests where company_id = :c and status = 'PENDING' and approver_employee_id is null", p),
                    count("""
                            select count(distinct employee_id) from payflow.leave_requests where company_id = :c and status = 'APPROVED'
                              and :d between start_date and end_date
                            """, p)));
        }
        if (principal.has("payroll_run:read")) {
            out.put("payroll", payroll(c));
        }
        if (principal.has("payment:read")) {
            Map<String, Object> p = Map.of("c", c);
            record Last(String period, BigDecimal net, BigDecimal cost, String currency) {
            }
            Last last = jdbc.sql("""
                    select p.name, r.total_net, r.total_gross + r.total_employer_contributions, r.currency from payflow.payroll_runs r
                    join payflow.payroll_periods p on p.company_id = r.company_id and p.id = r.period_id
                    where r.company_id = :c and r.status = 'FINALIZED' order by p.period_start desc limit 1
                    """).param("c", c).query((rs, n) -> new Last(rs.getString(1), rs.getBigDecimal(2), rs.getBigDecimal(3), rs.getString(4)))
                    .optional().orElse(new Last(null, null, null, null));
            out.put("finance", new FinanceSection(
                    count("select count(*) from payflow.payroll_runs where company_id = :c and status = 'SUBMITTED'", p),
                    count("select count(*) from payflow.payment_batches where company_id = :c and status in ('DRAFT', 'AUTHORIZED', 'PROCESSING', 'PARTIALLY_FAILED')", p),
                    count("""
                            select count(*) from payflow.payment_transactions t where t.company_id = :c and t.status = 'FAILED'
                              and not exists (select 1 from payflow.payment_transactions y where y.company_id = t.company_id and y.previous_attempt_id = t.id)
                              and exists (select 1 from payflow.payment_batches b where b.company_id = t.company_id and b.id = t.batch_id and b.status <> 'CANCELLED')
                            """, p),
                    last.period(), last.net(), last.cost(), last.currency()));
        }
        if (principal.has("membership:manage")) {
            Map<String, Object> p = Map.of("c", c);
            out.put("admin", new AdminSection(
                    count("select count(*) from payflow.memberships where company_id = :c and status = 'ACTIVE'", p),
                    count("select count(*) from payflow.invitations where company_id = :c and status = 'PENDING' and expires_at > now()", p),
                    count("select count(*) from payflow.departments where company_id = :c and status = 'ACTIVE'", p),
                    count("select count(*) from payflow.locations where company_id = :c and status = 'ACTIVE'", p)));
        }
        return out;
    }

    private PayrollSection payroll(UUID c) {
        record Period(UUID id, String code, String status, LocalDate paymentDate) {
        }
        Period period = jdbc.sql("""
                select id, code, status, payment_date from payflow.payroll_periods where company_id = :c
                order by case when status = 'FINALIZED' then 1 else 0 end, period_start limit 1
                """).param("c", c).query((rs, n) -> new Period(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                rs.getObject(4, LocalDate.class))).optional().orElse(null);
        if (period == null) {
            return new PayrollSection(null, null, null, null, null, null, null, null, 0, 0, 0);
        }
        record Run(UUID id, String status, Integer employees, BigDecimal gross, BigDecimal net, String currency) {
        }
        Run run = jdbc.sql("""
                select id, status, employee_count, total_gross, total_net, currency from payflow.payroll_runs
                where company_id = :c and period_id = :p and status <> 'VOID' order by run_number desc limit 1
                """).param("c", c).param("p", period.id()).query((rs, n) -> new Run(rs.getObject(1, UUID.class), rs.getString(2),
                (Integer) rs.getObject(3), rs.getBigDecimal(4), rs.getBigDecimal(5), rs.getString(6))).optional().orElse(null);
        long blocking = 0;
        long warnings = 0;
        if (run != null) {
            Map<String, Object> p = Map.of("c", c, "r", run.id());
            String base = """
                    select count(*) from payflow.payroll_exceptions x join payflow.payroll_runs r on r.company_id = x.company_id and r.id = x.run_id
                      and r.calculation_version = x.calculation_version where x.company_id = :c and x.run_id = :r and x.status = 'OPEN'
                    """;
            blocking = count(base + " and x.severity = 'BLOCKING'", p);
            warnings = count(base + " and x.severity = 'WARNING'", p);
        }
        long inputs = count("select count(*) from payflow.payroll_variable_inputs where company_id = :c and period_id = :p and status = 'PENDING'",
                Map.of("c", c, "p", period.id()));
        return new PayrollSection(period.code(), period.status(), period.paymentDate(), run == null ? null : run.status(),
                run == null ? null : run.employees(), run == null ? null : run.gross(), run == null ? null : run.net(),
                run == null ? null : run.currency(), blocking, warnings, inputs);
    }

    private long count(String sql, Map<String, ?> params) {
        var spec = jdbc.sql(sql);
        for (var e : params.entrySet()) {
            spec = spec.param(e.getKey(), e.getValue());
        }
        return spec.query(Long.class).single();
    }
}
