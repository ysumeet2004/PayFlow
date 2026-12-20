package com.payflow.compensation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.payflow.compensation.SalaryCalculator.Breakdown;
import com.payflow.compensation.SalaryCalculator.CalcType;
import com.payflow.compensation.SalaryCalculator.Item;
import com.payflow.compensation.SalaryCalculator.Kind;
import com.payflow.compensation.SalaryCalculator.Line;
import com.payflow.shared.error.ApiException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SalaryCalculatorTest {

    private static final List<Item> STANDARD = List.of(
            new Item("BASIC", "Basic", Kind.EARNING, CalcType.PERCENT_OF_CTC, new BigDecimal("40"), null, 10, true),
            new Item("HRA", "HRA", Kind.EARNING, CalcType.PERCENT_OF_COMPONENT, new BigDecimal("50"), "BASIC", 20, true),
            new Item("CONV", "Conveyance", Kind.EARNING, CalcType.FIXED, new BigDecimal("1600"), null, 30, true),
            new Item("SPECIAL", "Special", Kind.EARNING, CalcType.BALANCING, null, null, 40, true),
            new Item("WELFARE", "Welfare", Kind.DEDUCTION, CalcType.FIXED, new BigDecimal("200"), null, 60, false),
            new Item("INSURANCE", "Insurance", Kind.EMPLOYER_CONTRIBUTION, CalcType.FIXED, new BigDecimal("500"), null, 80, false));

    @Test
    void splitsCtcAcrossComponentsAndBalances() {
        Breakdown b = SalaryCalculator.compute(new BigDecimal("1200000"), STANDARD, Map.of());
        assertThat(b.monthlyCtc()).isEqualByComparingTo("100000.00");
        assertThat(amount(b, "BASIC")).isEqualByComparingTo("40000.00");
        assertThat(amount(b, "HRA")).isEqualByComparingTo("20000.00");
        assertThat(amount(b, "CONV")).isEqualByComparingTo("1600.00");
        assertThat(amount(b, "SPECIAL")).isEqualByComparingTo("37900.00");
        assertThat(b.grossEarnings().add(b.employerContributions())).isEqualByComparingTo(b.monthlyCtc());
        assertThat(b.deductions()).isEqualByComparingTo("200.00");
        assertThat(b.netPay()).isEqualByComparingTo("99300.00");
    }

    @Test
    void roundsMonthlyCtcHalfUp() {
        Breakdown b = SalaryCalculator.compute(new BigDecimal("1000000"), STANDARD, Map.of());
        assertThat(b.monthlyCtc()).isEqualByComparingTo("83333.33");
        assertThat(b.monthlyCtc().scale()).isEqualTo(2);
        assertThat(b.lines()).allSatisfy(l -> assertThat(l.monthlyAmount().scale()).isEqualTo(2));
    }

    @Test
    void appliesOverridesBeforeDependentPercentages() {
        Breakdown b = SalaryCalculator.compute(new BigDecimal("1200000"), STANDARD, Map.of("BASIC", new BigDecimal("50000")));
        assertThat(amount(b, "HRA")).isEqualByComparingTo("25000.00");
        assertThat(amount(b, "SPECIAL")).isEqualByComparingTo("22900.00");
    }

    @Test
    void rejectsCtcThatCannotCoverFixedComponents() {
        assertThatThrownBy(() -> SalaryCalculator.compute(new BigDecimal("12000"), STANDARD, Map.of()))
                .isInstanceOf(ApiException.class)
                .extracting("reason").isEqualTo("CTC_TOO_LOW");
    }

    @Test
    void rejectsPercentageCycles() {
        List<Item> cyclic = List.of(
                new Item("A", "A", Kind.EARNING, CalcType.PERCENT_OF_COMPONENT, BigDecimal.TEN, "B", 1, true),
                new Item("B", "B", Kind.EARNING, CalcType.PERCENT_OF_COMPONENT, BigDecimal.TEN, "A", 2, true));
        assertThatThrownBy(() -> SalaryCalculator.validateStructure(cyclic))
                .isInstanceOf(ApiException.class).extracting("reason").isEqualTo("STRUCTURE_INVALID");
    }

    @Test
    void rejectsTwoBalancingComponentsAndOverridesOnBalancing() {
        List<Item> twoBalancing = List.of(
                new Item("A", "A", Kind.EARNING, CalcType.BALANCING, null, null, 1, true),
                new Item("B", "B", Kind.EARNING, CalcType.BALANCING, null, null, 2, true));
        assertThatThrownBy(() -> SalaryCalculator.validateStructure(twoBalancing)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> SalaryCalculator.compute(new BigDecimal("1200000"), STANDARD, Map.of("SPECIAL", BigDecimal.ONE)))
                .isInstanceOf(ApiException.class);
    }

    private static BigDecimal amount(Breakdown b, String code) {
        return b.lines().stream().filter(l -> l.code().equals(code)).map(Line::monthlyAmount).findFirst().orElseThrow();
    }
}
