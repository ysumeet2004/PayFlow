package com.payflow.payroll.run;

import com.payflow.attendance.WorkCalendar;
import com.payflow.attendance.WorkCalendar.Day;
import com.payflow.compensation.SalaryCalculator;
import com.payflow.compensation.SalaryCalculator.Breakdown;
import com.payflow.compensation.StructureService;
import com.payflow.payroll.period.PayrollPeriodService.PeriodView;
import com.payflow.payroll.run.PayrollEngine.Days;
import com.payflow.payroll.run.PayrollEngine.Input;
import com.payflow.payroll.run.PayrollEngine.OutLine;
import com.payflow.payroll.run.PayrollEngine.Result;
import com.payflow.payroll.run.PayrollEngine.Rules;
import com.payflow.payroll.run.PayrollEngine.Segment;
import com.payflow.payroll.settings.PayrollSettingsView;
import com.payflow.shared.error.ApiException;
import com.payflow.shared.money.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Component
class PayrollCalculator {

    record Issue(UUID employeeId, String severity, String code, String message) {
    }

    record EmployeeResult(UUID employeeId, Result result, BigDecimal denominator, BigDecimal employed, BigDecimal lop,
            Map<String, Object> snapshot) {
    }

    record Outcome(List<EmployeeResult> results, List<Issue> issues) {
    }

    private record Emp(UUID id, String code, String name, String department, String designation, String location, LocalDate hire,
            LocalDate termination) {
    }

    private record Assignment(UUID id, UUID versionId, String structureName, int versionNo, String versionStatus, BigDecimal annualCtc,
            String currency, LocalDate from, LocalDate to, Map<String, BigDecimal> overrides) {
    }

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(PayrollCalculator.class);
    private static final TypeReference<Map<String, BigDecimal>> OVERRIDES = new TypeReference<>() {
    };
    private static final BigDecimal HALF = new BigDecimal("0.5");
    private static final BigDecimal THIRTY = BigDecimal.valueOf(30);

    private final JdbcClient jdbc;
    private final WorkCalendar calendar;
    private final StructureService structures;
    private final JsonMapper json;

    PayrollCalculator(JdbcClient jdbc, WorkCalendar calendar, StructureService structures, JsonMapper json) {
        this.jdbc = jdbc;
        this.calendar = calendar;
        this.structures = structures;
        this.json = json;
    }

    java.util.Set<UUID> eligibleIds(UUID companyId, PeriodView period) {
        return new java.util.HashSet<>(jdbc.sql("""
                select e.id from payflow.employees e
                where e.company_id = :c and e.payroll_eligible and e.hire_date is not null and e.hire_date <= :end
                  and (e.termination_date is null or e.termination_date >= :start) and e.employment_status <> 'PENDING_REVIEW'
                """).param("c", companyId).param("start", period.periodStart()).param("end", period.periodEnd()).query(UUID.class).list());
    }

    Outcome calculate(UUID companyId, PeriodView period, PayrollSettingsView settings, String currency, LocalDate today) {
        List<EmployeeResult> results = new ArrayList<>();
        List<Issue> issues = new ArrayList<>();
        List<Emp> employees = jdbc.sql("""
                select e.id, e.employee_code, e.first_name || ' ' || e.last_name as name, d.name as department, g.title as designation,
                       l.name as location, e.hire_date, e.termination_date
                from payflow.employees e
                left join payflow.departments d on d.company_id = e.company_id and d.id = e.department_id
                left join payflow.designations g on g.company_id = e.company_id and g.id = e.designation_id
                left join payflow.locations l on l.company_id = e.company_id and l.id = e.location_id
                where e.company_id = :c and e.payroll_eligible and e.hire_date is not null and e.hire_date <= :end
                  and (e.termination_date is null or e.termination_date >= :start) and e.employment_status <> 'PENDING_REVIEW'
                order by e.employee_code
                """).param("c", companyId).param("start", period.periodStart()).param("end", period.periodEnd())
                .query((rs, n) -> new Emp(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getObject(7, LocalDate.class), rs.getObject(8, LocalDate.class)))
                .list();
        if (employees.isEmpty()) {
            issues.add(new Issue(null, "BLOCKING", "NO_EMPLOYEES", "Nobody is on payroll in " + period.code()));
        }
        Map<UUID, BigDecimal> previousNet = previousNet(companyId, period);
        for (Emp emp : employees) {
            try {
                EmployeeResult r = employee(companyId, period, settings, currency, today, emp, issues, previousNet.get(emp.id()));
                if (r != null) {
                    results.add(r);
                }
            } catch (ApiException e) {
                issues.add(new Issue(emp.id(), "BLOCKING", "CALCULATION_ERROR", e.getMessage()));
            } catch (RuntimeException e) {
                LOG.warn("Payroll calculation failed for employee {}", emp.id(), e);
                issues.add(new Issue(emp.id(), "BLOCKING", "CALCULATION_ERROR", "The calculation failed unexpectedly; check the salary and attendance data"));
            }
        }
        return new Outcome(results, issues);
    }

    private EmployeeResult employee(UUID companyId, PeriodView period, PayrollSettingsView s, String currency, LocalDate today, Emp emp,
            List<Issue> issues, BigDecimal previousNet) {
        LocalDate start = max(period.periodStart(), emp.hire());
        LocalDate end = emp.termination() == null ? period.periodEnd() : min(period.periodEnd(), emp.termination());
        List<Assignment> assignments = assignments(companyId, emp.id(), start, end);
        if (assignments.isEmpty()) {
            issues.add(new Issue(emp.id(), "BLOCKING", "NO_SALARY_ASSIGNMENT", emp.name() + " has no salary for " + period.code()));
            return null;
        }
        if (assignments.get(0).from().isAfter(start)) {
            issues.add(new Issue(emp.id(), "BLOCKING", "NO_SALARY_ASSIGNMENT",
                    emp.name() + " has no salary from " + start + " to " + assignments.get(0).from().minusDays(1)));
            return null;
        }
        boolean blocked = false;
        for (Assignment a : assignments) {
            if (!currency.equals(a.currency())) {
                issues.add(new Issue(emp.id(), "BLOCKING", "CURRENCY_MISMATCH", "Salary is in " + a.currency() + " but payroll runs in " + currency));
                blocked = true;
            }
            boolean valid = !"DRAFT".equals(a.versionStatus())
                    && structures.versionInEffect(companyId, a.versionId(), a.from()).map(a.versionId()::equals).orElse(false);
            if (!valid) {
                issues.add(new Issue(emp.id(), "BLOCKING", "STRUCTURE_VERSION_INVALID",
                        a.structureName() + " v" + a.versionNo() + " is not the version in effect on " + a.from()));
                blocked = true;
            }
        }
        if (blocked) {
            return null;
        }
        List<Day> month = calendar.days(companyId, emp.id(), period.periodStart(), period.periodEnd());
        String basis = s.prorationBasis();
        long calendarEmployed = ChronoUnit.DAYS.between(start, end) + 1;
        BigDecimal denominator;
        BigDecimal employed;
        if ("WORKING_DAYS".equals(basis)) {
            denominator = BigDecimal.valueOf(month.stream().filter(d -> d.workingDay() && d.holiday() == null).count());
            employed = BigDecimal.valueOf(month.stream().filter(Day::scheduled).count());
            if (denominator.signum() == 0) {
                issues.add(new Issue(emp.id(), "BLOCKING", "NO_WORKING_DAYS", "The work schedule has no working days in " + period.code()));
                return null;
            }
        } else if ("FIXED_30".equals(basis)) {
            denominator = THIRTY;
            boolean fullMonth = start.equals(period.periodStart()) && end.equals(period.periodEnd());
            employed = fullMonth ? THIRTY : BigDecimal.valueOf(Math.min(30, calendarEmployed));
        } else {
            denominator = BigDecimal.valueOf(period.periodStart().lengthOfMonth());
            employed = BigDecimal.valueOf(calendarEmployed);
        }
        List<Segment> segments = new ArrayList<>();
        List<Map<String, Object>> assignmentSnapshots = new ArrayList<>();
        for (Assignment a : assignments) {
            LocalDate from = max(a.from(), start);
            LocalDate to = a.to() == null ? end : min(a.to(), end);
            BigDecimal covered;
            if ("WORKING_DAYS".equals(basis)) {
                covered = BigDecimal.valueOf(month.stream().filter(d -> d.scheduled() && !d.date().isBefore(from) && !d.date().isAfter(to)).count());
            } else {
                BigDecimal calendarDays = BigDecimal.valueOf(ChronoUnit.DAYS.between(from, to) + 1);
                covered = "FIXED_30".equals(basis)
                        ? employed.multiply(calendarDays).divide(BigDecimal.valueOf(calendarEmployed), Money.RATE_SCALE, RoundingMode.HALF_UP)
                        : calendarDays;
            }
            Breakdown b = SalaryCalculator.compute(a.annualCtc(), structures.calculatorItems(companyId, a.versionId()), a.overrides());
            segments.add(new Segment(b, covered));
            Map<String, Object> snap = new LinkedHashMap<>();
            snap.put("assignmentId", a.id().toString());
            snap.put("salaryAssignmentId", a.id().toString());
            snap.put("structure", a.structureName());
            snap.put("structureVersionId", a.versionId().toString());
            snap.put("structureVersionNo", a.versionNo());
            snap.put("annualCtc", a.annualCtc().toPlainString());
            snap.put("from", from.toString());
            snap.put("to", to.toString());
            snap.put("coveredDays", covered.stripTrailingZeros().toPlainString());
            snap.put("monthlyLines", b.lines().stream().map(l -> Map.of("code", l.code(), "kind", l.kind().name(),
                    "amount", l.monthlyAmount().toPlainString(), "prorated", l.prorated())).toList());
            assignmentSnapshots.add(snap);
        }
        LocalDate countUntil = min(end, period.cutoffDate());
        Map<String, Integer> counts = new HashMap<>();
        BigDecimal lop = BigDecimal.ZERO;
        long overtimeMinutes = 0;
        Set<LocalDate> recorded = new java.util.HashSet<>();
        record Att(LocalDate date, String status, String source, Boolean paid, int overtime) {
        }
        List<Att> attendance = jdbc.sql("""
                select a.work_date, a.status, a.source, t.paid, a.overtime_minutes
                from payflow.attendance_records a
                left join payflow.leave_requests r on r.company_id = a.company_id and r.id = a.leave_request_id
                left join payflow.leave_types t on t.company_id = r.company_id and t.id = r.leave_type_id
                where a.company_id = :c and a.employee_id = :e and a.work_date between :from and :to
                """).param("c", companyId).param("e", emp.id()).param("from", start).param("to", countUntil)
                .query((rs, n) -> new Att(rs.getObject(1, LocalDate.class), rs.getString(2), rs.getString(3), (Boolean) rs.getObject(4), rs.getInt(5)))
                .list();
        for (Att a : attendance) {
            recorded.add(a.date());
            counts.merge(a.status(), 1, Integer::sum);
            overtimeMinutes += a.overtime();
            boolean leave = "LEAVE".equals(a.source());
            boolean unpaidLeave = leave && Boolean.FALSE.equals(a.paid());
            if ("ABSENT".equals(a.status())) {
                lop = lop.add(BigDecimal.ONE);
            } else if ("ON_LEAVE".equals(a.status()) && unpaidLeave) {
                lop = lop.add(BigDecimal.ONE);
            } else if ("HALF_DAY".equals(a.status()) && (!leave || unpaidLeave)) {
                lop = lop.add(HALF);
            }
        }
        LocalDate missingUntil = min(countUntil, today);
        long missing = month.stream().filter(d -> d.scheduled() && !d.date().isBefore(start) && !d.date().isAfter(missingUntil)
                && !recorded.contains(d.date())).count();
        if (missing > 0 && "ABSENT".equals(s.missingAttendancePolicy())) {
            lop = lop.add(BigDecimal.valueOf(missing));
            issues.add(new Issue(emp.id(), "WARNING", "MISSING_ATTENDANCE", missing + " working day(s) without attendance were counted as absent"));
        }
        if ("FIXED_30".equals(basis) && lop.compareTo(employed) > 0) {
            lop = employed;
        }
        record In(String type, String label, BigDecimal amount) {
        }
        List<In> inputs = jdbc.sql("""
                select input_type, label, amount from payflow.payroll_variable_inputs
                where company_id = :c and period_id = :p and employee_id = :e and status = 'APPROVED' order by created_at
                """).param("c", companyId).param("p", period.id()).param("e", emp.id())
                .query((rs, n) -> new In(rs.getString(1), rs.getString(2), rs.getBigDecimal(3))).list();
        BigDecimal overtimeHours = BigDecimal.valueOf(overtimeMinutes).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP)
                .add(inputs.stream().filter(i -> "OVERTIME_HOURS".equals(i.type())).map(In::amount).reduce(BigDecimal.ZERO, BigDecimal::add));
        List<Input> money = inputs.stream().filter(i -> !"OVERTIME_HOURS".equals(i.type())).map(i -> new Input(i.type(), i.label(), i.amount())).toList();
        Rules rules = new Rules(s.overtimeEnabled(), s.overtimeMultiplier(), s.overtimeBaseComponentCode(), s.standardMinutesPerDay(),
                "NEAREST_1".equals(s.netRounding()));
        Result result = PayrollEngine.run(new Days(denominator, employed, lop), segments, money, overtimeHours, rules);
        for (String w : result.warnings()) {
            issues.add(new Issue(emp.id(), "WARNING", w, "OVERTIME_IGNORED".equals(w)
                    ? overtimeHours.toPlainString() + " overtime hours were not paid because overtime is disabled"
                    : "Overtime base component " + s.overtimeBaseComponentCode() + " is not in the salary structure"));
        }
        if (result.net().signum() < 0) {
            issues.add(new Issue(emp.id(), "BLOCKING", "NEGATIVE_NET", "Net pay is " + result.net().toPlainString()));
        }
        warnings(companyId, period, emp, issues, result, previousNet);
        Map<String, Object> bank = jdbc.sql("""
                select account_number_last4, bank_name from payflow.employee_bank_accounts where company_id = :c and employee_id = :e and status = 'VERIFIED'
                """).param("c", companyId).param("e", emp.id())
                .query((rs, n) -> Map.<String, Object>of("last4", rs.getString(1), "bankName", rs.getString(2))).optional().orElse(Map.of());
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("employee", Map.of("id", emp.id().toString(), "code", emp.code(), "name", emp.name(),
                "department", nz(emp.department()), "designation", nz(emp.designation()), "location", nz(emp.location()),
                "hireDate", emp.hire().toString(), "terminationDate", emp.termination() == null ? "" : emp.termination().toString()));
        snapshot.put("bank", bank);
        snapshot.put("period", Map.of("code", period.code(), "start", period.periodStart().toString(), "end", period.periodEnd().toString(),
                "cutoff", period.cutoffDate().toString(), "paymentDate", period.paymentDate().toString()));
        snapshot.put("settings", Map.of("versionId", s.id().toString(), "versionNo", s.versionNo(), "prorationBasis", basis,
                "missingAttendancePolicy", s.missingAttendancePolicy(), "netRounding", s.netRounding(), "overtimeEnabled", s.overtimeEnabled()));
        snapshot.put("salaryAssignmentId", assignments.get(assignments.size() - 1).id().toString());
        snapshot.put("assignments", assignmentSnapshots);
        snapshot.put("days", Map.of("denominator", strip(denominator), "employed", strip(employed), "lop", strip(lop),
                "payable", strip(result.payableDays())));
        snapshot.put("attendance", counts);
        snapshot.put("overtimeHours", result.overtimeHours().toPlainString());
        snapshot.put("inputs", inputs.stream().map(i -> Map.of("type", i.type(), "label", i.label(), "amount", i.amount().toPlainString())).toList());
        snapshot.put("lines", result.lines().stream().map(l -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", l.lineType());
            m.put("code", l.code());
            m.put("name", l.name());
            m.put("amount", l.amount().toPlainString());
            m.put("formula", l.formula());
            return m;
        }).toList());
        snapshot.put("totals", Map.of("gross", result.gross().toPlainString(), "deductions", result.deductions().toPlainString(),
                "employerContributions", result.employerContributions().toPlainString(), "rounding", result.rounding().toPlainString(),
                "net", result.net().toPlainString()));
        snapshot.put("currency", currency);
        return new EmployeeResult(emp.id(), result, denominator, employed, lop, snapshot);
    }

    private void warnings(UUID companyId, PeriodView period, Emp emp, List<Issue> issues, Result result, BigDecimal previousNet) {
        boolean verified = jdbc.sql("""
                select exists (select 1 from payflow.employee_bank_accounts where company_id = :c and employee_id = :e and status = 'VERIFIED')
                """).param("c", companyId).param("e", emp.id()).query(Boolean.class).single();
        if (!verified) {
            issues.add(new Issue(emp.id(), "WARNING", "BANK_NOT_VERIFIED", emp.name() + " has no verified bank account"));
        }
        int pending = jdbc.sql("""
                select (select count(*) from payflow.leave_requests where company_id = :c and employee_id = :e and status = 'PENDING'
                          and start_date <= :end and end_date >= :start)
                     + (select count(*) from payflow.attendance_corrections where company_id = :c and employee_id = :e and status = 'PENDING'
                          and work_date between :start and :end)
                """).param("c", companyId).param("e", emp.id()).param("start", period.periodStart()).param("end", period.periodEnd())
                .query(Integer.class).single();
        if (pending > 0) {
            issues.add(new Issue(emp.id(), "WARNING", "PENDING_REQUESTS", pending + " leave or attendance request(s) are still pending"));
        }
        if (!emp.hire().isBefore(period.periodStart())) {
            issues.add(new Issue(emp.id(), "WARNING", "JOINER", emp.name() + " joined on " + emp.hire()));
        }
        if (emp.termination() != null && !emp.termination().isAfter(period.periodEnd())) {
            issues.add(new Issue(emp.id(), "WARNING", "LEAVER", emp.name() + " leaves on " + emp.termination()));
        }
        if (previousNet != null && previousNet.signum() > 0) {
            BigDecimal change = result.net().subtract(previousNet).abs().divide(previousNet, 4, RoundingMode.HALF_UP);
            if (change.compareTo(new BigDecimal("0.25")) > 0) {
                issues.add(new Issue(emp.id(), "WARNING", "NET_VARIANCE", "Net pay changed " + change.movePointRight(2).setScale(0, RoundingMode.HALF_UP)
                        + "% from the last finalized payroll (" + previousNet.toPlainString() + ")"));
            }
        }
    }

    private Map<UUID, BigDecimal> previousNet(UUID companyId, PeriodView period) {
        Map<UUID, BigDecimal> map = new HashMap<>();
        jdbc.sql("""
                select res.employee_id, res.net_pay from payflow.payroll_results res
                join payflow.payroll_runs r on r.company_id = res.company_id and r.id = res.run_id
                join payflow.payroll_periods p on p.company_id = r.company_id and p.id = r.period_id
                where res.company_id = :c and res.is_current and r.status = 'FINALIZED' and r.run_type = 'REGULAR'
                  and p.period_start = (select max(p2.period_start) from payflow.payroll_periods p2
                                        where p2.company_id = :c and p2.status = 'FINALIZED' and p2.period_start < :s)
                """).param("c", companyId).param("s", period.periodStart())
                .query((rs, n) -> map.put(rs.getObject(1, UUID.class), rs.getBigDecimal(2))).list();
        return map;
    }

    private List<Assignment> assignments(UUID companyId, UUID employeeId, LocalDate from, LocalDate to) {
        return jdbc.sql("""
                select a.id, a.structure_version_id, s.name, v.version_no, v.status, a.annual_ctc, a.currency, a.effective_from, a.effective_to,
                       a.overrides
                from payflow.salary_assignments a
                join payflow.salary_structure_versions v on v.company_id = a.company_id and v.id = a.structure_version_id
                join payflow.salary_structures s on s.company_id = v.company_id and s.id = v.structure_id
                where a.company_id = :c and a.employee_id = :e and a.effective_from <= :to and (a.effective_to is null or a.effective_to >= :from)
                order by a.effective_from
                """).param("c", companyId).param("e", employeeId).param("from", from).param("to", to)
                .query((rs, n) -> new Assignment(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getInt(4),
                        rs.getString(5), rs.getBigDecimal(6), rs.getString(7), rs.getObject(8, LocalDate.class), rs.getObject(9, LocalDate.class),
                        StructureService.normalize(json.readValue(rs.getString(10), OVERRIDES))))
                .list();
    }

    static List<OutLine> lines(Result r) {
        return r.lines();
    }

    private static LocalDate max(LocalDate a, LocalDate b) {
        return a.isAfter(b) ? a : b;
    }

    private static LocalDate min(LocalDate a, LocalDate b) {
        return a.isBefore(b) ? a : b;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String strip(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }
}
