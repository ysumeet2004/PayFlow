package com.payflow.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import com.payflow.compensation.SalaryCalculator.Breakdown;
import com.payflow.compensation.SalaryCalculator.Kind;
import com.payflow.compensation.SalaryCalculator.Line;
import com.payflow.payroll.run.PayrollEngine;
import com.payflow.payroll.run.PayrollEngine.Days;
import com.payflow.payroll.run.PayrollEngine.Input;
import com.payflow.payroll.run.PayrollEngine.OutLine;
import com.payflow.payroll.run.PayrollEngine.Result;
import com.payflow.payroll.run.PayrollEngine.Rules;
import com.payflow.payroll.run.PayrollEngine.Segment;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class PayrollEngineTest {

    private static final Rules PLAIN = new Rules(false, new BigDecimal("1.5"), "BASIC", 480, false);

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    private static Breakdown salary(String basic, String allowance, String pf, String employerPf) {
        List<Line> lines = List.of(
                new Line("BASIC", "Basic", Kind.EARNING, d(basic), 1, true),
                new Line("FIXED", "Fixed allowance", Kind.EARNING, d(allowance), 2, false),
                new Line("PF", "Provident fund", Kind.DEDUCTION, d(pf), 3, true),
                new Line("EPF", "Employer PF", Kind.EMPLOYER_CONTRIBUTION, d(employerPf), 4, true));
        return new Breakdown(d("0"), lines, d("0"), d("0"), d("0"), d("0"));
    }

    private static BigDecimal amount(Result r, String code) {
        return r.lines().stream().filter(l -> l.code().equals(code)).map(OutLine::amount).findFirst().orElseThrow();
    }

    @Test
    void fullMonthPaysMonthlyAmounts() {
        Result r = PayrollEngine.run(new Days(d("31"), d("31"), d("0")), List.of(new Segment(salary("30000", "5000", "1800", "1800"), d("31"))),
                List.of(), BigDecimal.ZERO, PLAIN);
        assertThat(r.gross()).isEqualByComparingTo("35000");
        assertThat(r.deductions()).isEqualByComparingTo("1800");
        assertThat(r.employerContributions()).isEqualByComparingTo("1800");
        assertThat(r.net()).isEqualByComparingTo("33200");
        assertThat(r.payableDays()).isEqualByComparingTo("31");
    }

    @Test
    void lossOfPayReducesOnlyProratedLines() {
        Result r = PayrollEngine.run(new Days(d("30"), d("30"), d("2")), List.of(new Segment(salary("30000", "5000", "1800", "1800"), d("30"))),
                List.of(), BigDecimal.ZERO, PLAIN);
        assertThat(amount(r, "BASIC")).isEqualByComparingTo("28000");
        assertThat(amount(r, "FIXED")).isEqualByComparingTo("5000");
        assertThat(amount(r, "PF")).isEqualByComparingTo("1680");
        assertThat(r.payableDays()).isEqualByComparingTo("28");
        assertThat(r.lines().get(0).formula()).isEqualTo("30000 × 28/30");
    }

    @Test
    void joinerIsProratedByEmployedDays() {
        Result r = PayrollEngine.run(new Days(d("31"), d("16"), d("0")), List.of(new Segment(salary("31000", "0", "0", "0"), d("16"))),
                List.of(), BigDecimal.ZERO, PLAIN);
        assertThat(amount(r, "BASIC")).isEqualByComparingTo("16000");
    }

    @Test
    void midMonthRevisionIsWeightedBySegment() {
        Result r = PayrollEngine.run(new Days(d("30"), d("30"), d("0")),
                List.of(new Segment(salary("20000", "1000", "0", "0"), d("15")), new Segment(salary("30000", "3000", "0", "0"), d("15"))),
                List.of(), BigDecimal.ZERO, PLAIN);
        assertThat(amount(r, "BASIC")).isEqualByComparingTo("25000");
        assertThat(amount(r, "FIXED")).isEqualByComparingTo("2000");
    }

    @Test
    void overtimeUsesBaseComponentHourlyRate() {
        Rules rules = new Rules(true, new BigDecimal("1.5"), "BASIC", 480, false);
        Result r = PayrollEngine.run(new Days(d("26"), d("26"), d("0")), List.of(new Segment(salary("26000", "0", "0", "0"), d("26"))),
                List.of(), d("4"), rules);
        assertThat(amount(r, "OVERTIME")).isEqualByComparingTo("750");
        assertThat(r.warnings()).isEmpty();
    }

    @Test
    void overtimeIsIgnoredWithWarningWhenDisabled() {
        Result r = PayrollEngine.run(new Days(d("26"), d("26"), d("0")), List.of(new Segment(salary("26000", "0", "0", "0"), d("26"))),
                List.of(), d("4"), PLAIN);
        assertThat(r.warnings()).containsExactly("OVERTIME_IGNORED");
        assertThat(r.lines()).noneMatch(l -> l.code().equals("OVERTIME"));
    }

    @Test
    void variableInputsAndRounding() {
        Rules rules = new Rules(false, BigDecimal.ONE, "BASIC", 480, true);
        Result r = PayrollEngine.run(new Days(d("30"), d("30"), d("1")), List.of(new Segment(salary("10000", "0", "0", "0"), d("30"))),
                List.of(new Input("BONUS", "Festival bonus", d("1000")), new Input("ONE_TIME_DEDUCTION", "Laptop damage", d("250"))),
                BigDecimal.ZERO, rules);
        assertThat(amount(r, "BASIC")).isEqualByComparingTo("9666.67");
        assertThat(r.gross()).isEqualByComparingTo("10666.67");
        assertThat(r.deductions()).isEqualByComparingTo("250");
        assertThat(r.rounding()).isEqualByComparingTo("0.33");
        assertThat(r.net()).isEqualByComparingTo("10417");
        assertThat(r.net()).isEqualByComparingTo(r.gross().subtract(r.deductions()).add(r.rounding()));
    }

    @Test
    void payableDaysNeverNegative() {
        Result r = PayrollEngine.run(new Days(d("30"), d("3"), d("5")), List.of(new Segment(salary("30000", "0", "0", "0"), d("3"))),
                List.of(), BigDecimal.ZERO, PLAIN);
        assertThat(r.payableDays()).isEqualByComparingTo("0");
        assertThat(r.gross()).isEqualByComparingTo("0");
    }
}
