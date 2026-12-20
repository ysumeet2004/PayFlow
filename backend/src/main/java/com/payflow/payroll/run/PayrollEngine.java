package com.payflow.payroll.run;

import com.payflow.compensation.SalaryCalculator.Breakdown;
import com.payflow.compensation.SalaryCalculator.Kind;
import com.payflow.compensation.SalaryCalculator.Line;
import com.payflow.shared.money.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class PayrollEngine {

    public record Segment(Breakdown breakdown, BigDecimal coveredDays) {
    }

    public record Input(String type, String label, BigDecimal amount) {
    }

    public record Rules(boolean overtimeEnabled, BigDecimal overtimeMultiplier, String overtimeBaseCode, int standardMinutesPerDay,
            boolean roundNetToUnit) {
    }

    public record Days(BigDecimal denominator, BigDecimal employed, BigDecimal lop) {
    }

    public record OutLine(String lineType, String code, String name, BigDecimal amount, BigDecimal fullAmount, String formula, int order) {
    }

    public record Result(List<OutLine> lines, BigDecimal gross, BigDecimal deductions, BigDecimal employerContributions, BigDecimal net,
            BigDecimal rounding, BigDecimal payableDays, BigDecimal overtimeHours, List<String> warnings) {
    }

    private static final BigDecimal SIXTY = BigDecimal.valueOf(60);

    private PayrollEngine() {
    }

    public static Result run(Days days, List<Segment> segments, List<Input> inputs, BigDecimal overtimeHours, Rules rules) {
        if (days.denominator().signum() <= 0) {
            throw new IllegalArgumentException("denominator must be positive");
        }
        BigDecimal payable = days.employed().subtract(days.lop()).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
        BigDecimal employed = days.employed();
        Map<String, Accumulator> byCode = new LinkedHashMap<>();
        for (Segment s : segments) {
            BigDecimal weight = employed.signum() == 0 ? BigDecimal.ZERO : Money.rate(s.coveredDays(), employed);
            BigDecimal segmentPayable = payable.multiply(weight, Money.CONTEXT);
            for (Line line : s.breakdown().lines()) {
                Accumulator acc = byCode.computeIfAbsent(line.code(), k -> new Accumulator(line));
                BigDecimal factor = line.prorated()
                        ? segmentPayable.divide(days.denominator(), Money.RATE_SCALE, RoundingMode.HALF_UP)
                        : weight;
                acc.amount = acc.amount.add(line.monthlyAmount().multiply(factor, Money.CONTEXT));
                acc.full = acc.full.add(line.monthlyAmount().multiply(weight, Money.CONTEXT));
                acc.formula.add(line.prorated()
                        ? line.monthlyAmount().toPlainString() + " × " + strip(segmentPayable) + "/" + strip(days.denominator())
                        : segments.size() == 1 ? line.monthlyAmount().toPlainString() + " (not prorated)"
                        : line.monthlyAmount().toPlainString() + " × " + strip(s.coveredDays()) + "/" + strip(employed) + " (not prorated)");
            }
        }
        List<OutLine> lines = new ArrayList<>();
        for (Accumulator acc : byCode.values()) {
            BigDecimal amount = Money.of(acc.amount);
            if (amount.signum() == 0 && acc.full.signum() == 0) {
                continue;
            }
            lines.add(new OutLine(acc.line.kind().name(), acc.line.code(), acc.line.name(), amount, Money.of(acc.full),
                    String.join(" + ", acc.formula), acc.line.order()));
        }
        List<String> warnings = new ArrayList<>();
        BigDecimal hours = overtimeHours.setScale(2, RoundingMode.HALF_UP);
        if (hours.signum() > 0) {
            if (!rules.overtimeEnabled()) {
                warnings.add("OVERTIME_IGNORED");
            } else {
                Line base = segments.isEmpty() ? null : segments.get(segments.size() - 1).breakdown().lines().stream()
                        .filter(l -> l.code().equals(rules.overtimeBaseCode())).findFirst().orElse(null);
                if (base == null) {
                    warnings.add("OVERTIME_BASE_MISSING");
                } else {
                    BigDecimal hoursPerMonth = days.denominator().multiply(BigDecimal.valueOf(rules.standardMinutesPerDay()))
                            .divide(SIXTY, Money.RATE_SCALE, RoundingMode.HALF_UP);
                    BigDecimal hourly = base.monthlyAmount().divide(hoursPerMonth, Money.RATE_SCALE, RoundingMode.HALF_UP);
                    BigDecimal pay = Money.of(hourly.multiply(hours, Money.CONTEXT).multiply(rules.overtimeMultiplier(), Money.CONTEXT));
                    lines.add(new OutLine("EARNING", "OVERTIME", "Overtime", pay, null,
                            base.monthlyAmount().toPlainString() + " ÷ " + strip(hoursPerMonth) + "h × " + strip(hours) + "h × "
                                    + strip(rules.overtimeMultiplier()),
                            900));
                }
            }
        }
        int order = 950;
        for (Input in : inputs) {
            boolean deduction = "ONE_TIME_DEDUCTION".equals(in.type());
            lines.add(new OutLine(deduction ? "DEDUCTION" : "EARNING", in.type(), in.label(), Money.of(in.amount()), null,
                    "Variable input", order++));
        }
        BigDecimal gross = sum(lines, Kind.EARNING);
        BigDecimal deductions = sum(lines, Kind.DEDUCTION);
        BigDecimal employer = sum(lines, Kind.EMPLOYER_CONTRIBUTION);
        BigDecimal net = gross.subtract(deductions);
        BigDecimal rounding = rules.roundNetToUnit() ? Money.roundToNearestUnit(net).subtract(net) : Money.ZERO;
        return new Result(List.copyOf(lines), gross, deductions, employer, Money.of(net.add(rounding)), Money.of(rounding), payable, hours,
                List.copyOf(warnings));
    }

    private static BigDecimal sum(List<OutLine> lines, Kind kind) {
        return Money.of(lines.stream().filter(l -> l.lineType().equals(kind.name())).map(OutLine::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    private static String strip(BigDecimal value) {
        return value.setScale(4, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    private static final class Accumulator {
        private final Line line;
        private BigDecimal amount = BigDecimal.ZERO;
        private BigDecimal full = BigDecimal.ZERO;
        private final List<String> formula = new ArrayList<>();

        private Accumulator(Line line) {
            this.line = line;
        }
    }
}
