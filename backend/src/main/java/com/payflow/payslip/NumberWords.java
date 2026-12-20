package com.payflow.payslip;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class NumberWords {

    private static final String[] ONES = {"zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven",
        "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen"};
    private static final String[] TENS = {"", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety"};

    private NumberWords() {
    }

    public static String amount(BigDecimal value, String currency) {
        BigDecimal v = value.abs().setScale(2, RoundingMode.HALF_UP);
        long whole = v.longValue();
        int fraction = v.remainder(BigDecimal.ONE).movePointRight(2).intValue();
        String words = "INR".equals(currency) ? indian(whole) : international(whole);
        String minor = "INR".equals(currency) ? " paise" : " cents";
        String result = currency + " " + capitalize(words) + (fraction > 0 ? " and " + below100(fraction) + minor : "") + " only";
        return value.signum() < 0 ? "Minus " + result : result;
    }

    static String indian(long n) {
        if (n == 0) {
            return ONES[0];
        }
        StringBuilder sb = new StringBuilder();
        long crore = n / 10_000_000;
        n %= 10_000_000;
        long lakh = n / 100_000;
        n %= 100_000;
        long thousand = n / 1000;
        n %= 1000;
        if (crore > 0) {
            sb.append(indian(crore)).append(" crore ");
        }
        if (lakh > 0) {
            sb.append(below100((int) lakh)).append(" lakh ");
        }
        if (thousand > 0) {
            sb.append(below100((int) thousand)).append(" thousand ");
        }
        if (n > 0) {
            sb.append(below1000((int) n));
        }
        return sb.toString().trim();
    }

    static String international(long n) {
        if (n == 0) {
            return ONES[0];
        }
        String[] scales = {"", " thousand", " million", " billion", " trillion"};
        StringBuilder sb = new StringBuilder();
        int scale = 0;
        while (n > 0) {
            int chunk = (int) (n % 1000);
            if (chunk > 0) {
                sb.insert(0, below1000(chunk) + scales[scale] + " ");
            }
            n /= 1000;
            scale++;
        }
        return sb.toString().trim();
    }

    private static String below1000(int n) {
        if (n < 100) {
            return below100(n);
        }
        return ONES[n / 100] + " hundred" + (n % 100 == 0 ? "" : " " + below100(n % 100));
    }

    private static String below100(int n) {
        if (n < 20) {
            return ONES[n];
        }
        return TENS[n / 10] + (n % 10 == 0 ? "" : "-" + ONES[n % 10]);
    }

    private static String capitalize(String s) {
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
