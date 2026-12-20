package com.payflow.compensation;

import com.payflow.shared.error.ApiException;
import com.payflow.shared.money.Money;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class SalaryCalculator {

    public enum Kind { EARNING, DEDUCTION, EMPLOYER_CONTRIBUTION }

    public enum CalcType { FIXED, PERCENT_OF_CTC, PERCENT_OF_COMPONENT, BALANCING }

    public record Item(String code, String name, Kind kind, CalcType type, BigDecimal value, String baseCode, int order,
            boolean prorated) {
    }

    public record Line(String code, String name, Kind kind, BigDecimal monthlyAmount, int order, boolean prorated) {
    }

    public record Breakdown(BigDecimal monthlyCtc, List<Line> lines, BigDecimal grossEarnings, BigDecimal deductions,
            BigDecimal employerContributions, BigDecimal netPay) {
    }

    private SalaryCalculator() {
    }

    public static Breakdown compute(BigDecimal annualCtc, List<Item> items, Map<String, BigDecimal> overrides) {
        validateStructure(items);
        BigDecimal monthlyCtc = Money.monthly(annualCtc);
        Map<String, Item> byCode = new LinkedHashMap<>();
        items.forEach(i -> byCode.put(i.code(), i));
        for (String code : overrides.keySet()) {
            Item item = byCode.get(code);
            if (item == null || item.type() == CalcType.BALANCING) {
                throw ApiException.validation("overrides", "cannot override component " + code);
            }
        }
        Map<String, BigDecimal> amounts = new HashMap<>();
        for (Item item : items) {
            resolve(item, byCode, amounts, monthlyCtc, overrides, new java.util.HashSet<>());
        }
        Item balancing = items.stream().filter(i -> i.type() == CalcType.BALANCING).findFirst().orElse(null);
        if (balancing != null) {
            BigDecimal allocated = items.stream()
                    .filter(i -> i.type() != CalcType.BALANCING && i.kind() != Kind.DEDUCTION)
                    .map(i -> amounts.get(i.code()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal remainder = monthlyCtc.subtract(allocated);
            if (remainder.signum() < 0) {
                throw ApiException.rule("CTC_TOO_LOW", "The CTC does not cover the fixed components of this structure (short by "
                        + remainder.negate().toPlainString() + " per month)");
            }
            amounts.put(balancing.code(), Money.of(remainder));
        }
        List<Line> lines = new ArrayList<>();
        for (Item item : items) {
            lines.add(new Line(item.code(), item.name(), item.kind(), Money.of(amounts.get(item.code())), item.order(), item.prorated()));
        }
        lines.sort(Comparator.comparingInt(Line::order).thenComparing(Line::code));
        BigDecimal gross = sum(lines, Kind.EARNING);
        BigDecimal deductions = sum(lines, Kind.DEDUCTION);
        BigDecimal employer = sum(lines, Kind.EMPLOYER_CONTRIBUTION);
        return new Breakdown(monthlyCtc, List.copyOf(lines), gross, deductions, employer, gross.subtract(deductions));
    }

    public static void validateStructure(List<Item> items) {
        if (items.isEmpty()) {
            throw ApiException.rule("STRUCTURE_EMPTY", "A salary structure needs at least one component");
        }
        long balancing = items.stream().filter(i -> i.type() == CalcType.BALANCING).count();
        if (balancing > 1) {
            throw ApiException.rule("STRUCTURE_INVALID", "Only one balancing component is allowed");
        }
        Set<String> codes = new java.util.HashSet<>();
        for (Item item : items) {
            if (!codes.add(item.code())) {
                throw ApiException.rule("STRUCTURE_INVALID", "Component " + item.code() + " appears twice");
            }
        }
        boolean hasEarning = false;
        for (Item item : items) {
            hasEarning |= item.kind() == Kind.EARNING;
            if (item.type() == CalcType.BALANCING && item.kind() != Kind.EARNING) {
                throw ApiException.rule("STRUCTURE_INVALID", "The balancing component must be an earning");
            }
            if (item.type() == CalcType.PERCENT_OF_COMPONENT) {
                if (item.baseCode() == null || !codes.contains(item.baseCode())) {
                    throw ApiException.rule("STRUCTURE_INVALID", item.code() + " is based on a component missing from this structure");
                }
                Item base = items.stream().filter(i -> i.code().equals(item.baseCode())).findFirst().orElseThrow();
                if (base.type() == CalcType.BALANCING) {
                    throw ApiException.rule("STRUCTURE_INVALID", item.code() + " cannot be based on the balancing component");
                }
            }
            if (item.type() != CalcType.BALANCING && (item.value() == null || item.value().signum() < 0)) {
                throw ApiException.rule("STRUCTURE_INVALID", item.code() + " needs a non-negative value");
            }
            if ((item.type() == CalcType.PERCENT_OF_CTC || item.type() == CalcType.PERCENT_OF_COMPONENT)
                    && item.value().compareTo(Money.HUNDRED) > 0) {
                throw ApiException.rule("STRUCTURE_INVALID", item.code() + " percentage cannot exceed 100");
            }
        }
        if (!hasEarning) {
            throw ApiException.rule("STRUCTURE_INVALID", "A salary structure needs at least one earning");
        }
        Map<String, Item> byCode = new HashMap<>();
        items.forEach(i -> byCode.put(i.code(), i));
        for (Item item : items) {
            String cursor = item.baseCode();
            int depth = 0;
            while (cursor != null) {
                if (cursor.equals(item.code()) || ++depth > items.size()) {
                    throw ApiException.rule("STRUCTURE_INVALID", "Percentage components form a cycle at " + item.code());
                }
                Item next = byCode.get(cursor);
                cursor = next == null || next.type() != CalcType.PERCENT_OF_COMPONENT ? null : next.baseCode();
            }
        }
    }

    private static BigDecimal resolve(Item item, Map<String, Item> byCode, Map<String, BigDecimal> amounts, BigDecimal monthlyCtc,
            Map<String, BigDecimal> overrides, Set<String> visiting) {
        if (amounts.containsKey(item.code())) {
            return amounts.get(item.code());
        }
        if (item.type() == CalcType.BALANCING) {
            return BigDecimal.ZERO;
        }
        if (!visiting.add(item.code())) {
            throw ApiException.rule("STRUCTURE_INVALID", "Percentage components form a cycle at " + item.code());
        }
        BigDecimal amount;
        if (overrides.containsKey(item.code())) {
            BigDecimal override = overrides.get(item.code());
            if (override == null || override.signum() < 0) {
                throw ApiException.validation("overrides", item.code() + " must be zero or more");
            }
            amount = Money.of(override);
        } else {
            amount = switch (item.type()) {
                case FIXED -> Money.of(item.value());
                case PERCENT_OF_CTC -> Money.percentOf(monthlyCtc, item.value());
                case PERCENT_OF_COMPONENT -> Money.percentOf(
                        resolve(byCode.get(item.baseCode()), byCode, amounts, monthlyCtc, overrides, visiting), item.value());
                case BALANCING -> BigDecimal.ZERO;
            };
        }
        amounts.put(item.code(), amount);
        return amount;
    }

    private static BigDecimal sum(List<Line> lines, Kind kind) {
        return lines.stream().filter(l -> l.kind() == kind).map(Line::monthlyAmount).reduce(Money.ZERO, BigDecimal::add);
    }
}
