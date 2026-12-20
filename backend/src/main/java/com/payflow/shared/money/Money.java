package com.payflow.shared.money;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

public final class Money {

    public static final int SCALE = 2;
    public static final int RATE_SCALE = 10;
    public static final MathContext CONTEXT = MathContext.DECIMAL128;
    public static final BigDecimal ZERO = BigDecimal.ZERO.setScale(SCALE);
    public static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    public static final BigDecimal TWELVE = BigDecimal.valueOf(12);

    private Money() {
    }

    public static BigDecimal of(BigDecimal value) {
        return value == null ? ZERO : value.setScale(SCALE, RoundingMode.HALF_UP);
    }

    public static BigDecimal monthly(BigDecimal annual) {
        return annual.divide(TWELVE, SCALE, RoundingMode.HALF_UP);
    }

    public static BigDecimal percentOf(BigDecimal base, BigDecimal percent) {
        return base.multiply(percent, CONTEXT).divide(HUNDRED, SCALE, RoundingMode.HALF_UP);
    }

    public static BigDecimal rate(BigDecimal numerator, BigDecimal denominator) {
        if (denominator.signum() == 0) {
            return BigDecimal.ZERO;
        }
        return numerator.divide(denominator, RATE_SCALE, RoundingMode.HALF_UP);
    }

    public static BigDecimal scale(BigDecimal amount, BigDecimal factor) {
        return amount.multiply(factor, CONTEXT).setScale(SCALE, RoundingMode.HALF_UP);
    }

    public static BigDecimal roundToNearestUnit(BigDecimal amount) {
        return amount.setScale(0, RoundingMode.HALF_UP).setScale(SCALE);
    }
}
