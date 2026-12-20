package com.payflow.payslip;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class NumberWordsTest {

    @Test
    void indianGrouping() {
        assertThat(NumberWords.amount(new BigDecimal("101090.33"), "INR"))
                .isEqualTo("INR One lakh one thousand ninety and thirty-three paise only");
        assertThat(NumberWords.amount(new BigDecimal("25000000"), "INR")).isEqualTo("INR Two crore fifty lakh only");
    }

    @Test
    void internationalGrouping() {
        assertThat(NumberWords.amount(new BigDecimal("1234567.05"), "USD"))
                .isEqualTo("USD One million two hundred thirty-four thousand five hundred sixty-seven and five cents only");
    }

    @Test
    void zeroAndNegative() {
        assertThat(NumberWords.amount(BigDecimal.ZERO, "INR")).isEqualTo("INR Zero only");
        assertThat(NumberWords.amount(new BigDecimal("-15"), "USD")).isEqualTo("Minus USD Fifteen only");
    }
}
