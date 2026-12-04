package com.yubi.pricing.core.convention;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.time.Year;
import java.time.temporal.ChronoUnit;

/**
 * Deterministic fixed-income day-count fraction implementations.
 * Uses {@link MathContext#DECIMAL128} to eliminate intermediate binary floating-point drift.
 */
public sealed interface DayCountConvention
        permits DayCountConvention.Actual360,
                DayCountConvention.Actual365Fixed,
                DayCountConvention.ActualActualIsda,
                DayCountConvention.ActualActualIcma,
                DayCountConvention.Thirty360Us,
                DayCountConvention.ThirtyE360 {

    MathContext MC = MathContext.DECIMAL128;
    BigDecimal DAYS_360 = BigDecimal.valueOf(360);
    BigDecimal DAYS_365 = BigDecimal.valueOf(365);

    String code();

    /**
     * Computes the exact year fraction between {@code start} (inclusive) and {@code end} (exclusive).
     */
    BigDecimal yearFraction(LocalDate start, LocalDate end, LocalDate refStart, LocalDate refEnd, int frequency);

    default BigDecimal yearFraction(LocalDate start, LocalDate end) {
        return yearFraction(start, end, start, end, 1);
    }

    /**
     * Computes ACT/ACT (ICMA) year fraction across one or more notional periods anchored
     * backward from {@code anchorEnd} (used for zero-coupon bonds and first stubs).
     */
    static BigDecimal icmaBackwardYearFraction(
            LocalDate start,
            LocalDate end,
            LocalDate anchorEnd,
            int monthsPerPeriod,
            int frequency
    ) {
        validateDates(start, end);
        if (start.equals(end)) {
            return BigDecimal.ZERO;
        }
        BigDecimal total = BigDecimal.ZERO;
        LocalDate refEnd = anchorEnd;
        int step = 0;
        while (refEnd.isAfter(start)) {
            step++;
            LocalDate refStart = anchorEnd.minusMonths((long) step * monthsPerPeriod);
            LocalDate subStart = start.isAfter(refStart) ? start : refStart;
            LocalDate subEnd = end.isBefore(refEnd) ? end : refEnd;
            if (subEnd.isAfter(subStart)) {
                total = total.add(ActualActualIcma.INSTANCE.yearFraction(subStart, subEnd, refStart, refEnd, frequency), MC);
            }
            refEnd = refStart;
        }
        return total;
    }

    /**
     * Computes ACT/ACT (ICMA) year fraction across one or more notional periods anchored
     * forward from {@code anchorStart} (used for back stubs).
     */
    static BigDecimal icmaForwardYearFraction(
            LocalDate start,
            LocalDate end,
            LocalDate anchorStart,
            int monthsPerPeriod,
            int frequency
    ) {
        validateDates(start, end);
        if (start.equals(end)) {
            return BigDecimal.ZERO;
        }
        BigDecimal total = BigDecimal.ZERO;
        LocalDate refStart = anchorStart;
        int step = 0;
        while (refStart.isBefore(end)) {
            step++;
            LocalDate refEnd = anchorStart.plusMonths((long) step * monthsPerPeriod);
            LocalDate subStart = start.isAfter(refStart) ? start : refStart;
            LocalDate subEnd = end.isBefore(refEnd) ? end : refEnd;
            if (subEnd.isAfter(subStart)) {
                total = total.add(ActualActualIcma.INSTANCE.yearFraction(subStart, subEnd, refStart, refEnd, frequency), MC);
            }
            refStart = refEnd;
        }
        return total;
    }

    static DayCountConvention fromCode(String code) {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("Day-count convention code must not be blank");
        }
        return switch (code.trim().toUpperCase()) {
            case "ACT/360", "ACTUAL/360" -> Actual360.INSTANCE;
            case "ACT/365", "ACT/365F", "ACTUAL/365", "ACTUAL/365F" -> Actual365Fixed.INSTANCE;
            case "ACT/ACT", "ACT/ACT_ISDA", "ACTUAL/ACTUAL_ISDA" -> ActualActualIsda.INSTANCE;
            case "ACT/ACT_ICMA", "ACTUAL/ACTUAL_ICMA" -> ActualActualIcma.INSTANCE;
            case "30/360", "30/360_US", "THIRTY_360_US" -> Thirty360Us.INSTANCE;
            case "30E/360", "30/360_EURO", "THIRTY_E_360" -> ThirtyE360.INSTANCE;
            default -> throw new IllegalArgumentException("Unsupported day-count convention: " + code);
        };
    }

    private static void validateDates(LocalDate start, LocalDate end) {
        if (start == null || end == null) {
            throw new IllegalArgumentException("Start and end dates must not be null");
        }
        if (end.isBefore(start)) {
            throw new IllegalArgumentException("End date " + end + " cannot precede start date " + start);
        }
    }

    private static BigDecimal thirty360Fraction(int y1, int m1, int d1, int y2, int m2, int d2) {
        long numerator = 360L * (y2 - y1) + 30L * (m2 - m1) + (d2 - d1);
        return BigDecimal.valueOf(numerator).divide(DAYS_360, MC);
    }

    private static boolean isEndOfFebruary(LocalDate date) {
        return date.getMonthValue() == 2 && date.getDayOfMonth() == date.lengthOfMonth();
    }

    record Actual360() implements DayCountConvention {
        public static final Actual360 INSTANCE = new Actual360();

        @Override
        public String code() {
            return "ACT/360";
        }

        @Override
        public BigDecimal yearFraction(LocalDate start, LocalDate end, LocalDate refStart, LocalDate refEnd, int frequency) {
            validateDates(start, end);
            long days = ChronoUnit.DAYS.between(start, end);
            return BigDecimal.valueOf(days).divide(DAYS_360, MC);
        }
    }

    record Actual365Fixed() implements DayCountConvention {
        public static final Actual365Fixed INSTANCE = new Actual365Fixed();

        @Override
        public String code() {
            return "ACT/365F";
        }

        @Override
        public BigDecimal yearFraction(LocalDate start, LocalDate end, LocalDate refStart, LocalDate refEnd, int frequency) {
            validateDates(start, end);
            long days = ChronoUnit.DAYS.between(start, end);
            return BigDecimal.valueOf(days).divide(DAYS_365, MC);
        }
    }

    record ActualActualIsda() implements DayCountConvention {
        public static final ActualActualIsda INSTANCE = new ActualActualIsda();

        @Override
        public String code() {
            return "ACT/ACT_ISDA";
        }

        @Override
        public BigDecimal yearFraction(LocalDate start, LocalDate end, LocalDate refStart, LocalDate refEnd, int frequency) {
            validateDates(start, end);
            if (start.equals(end)) {
                return BigDecimal.ZERO;
            }
            int y1 = start.getYear();
            int y2 = end.getYear();
            if (y1 == y2) {
                long days = ChronoUnit.DAYS.between(start, end);
                return BigDecimal.valueOf(days).divide(BigDecimal.valueOf(Year.isLeap(y1) ? 366 : 365), MC);
            }
            LocalDate nextJan1 = LocalDate.of(y1 + 1, 1, 1);
            LocalDate endYearJan1 = LocalDate.of(y2, 1, 1);

            BigDecimal firstPart = BigDecimal.valueOf(ChronoUnit.DAYS.between(start, nextJan1))
                    .divide(BigDecimal.valueOf(Year.isLeap(y1) ? 366 : 365), MC);
            BigDecimal middleYears = BigDecimal.valueOf(Math.max(0, y2 - y1 - 1));
            BigDecimal lastPart = BigDecimal.valueOf(ChronoUnit.DAYS.between(endYearJan1, end))
                    .divide(BigDecimal.valueOf(Year.isLeap(y2) ? 366 : 365), MC);

            return firstPart.add(middleYears, MC).add(lastPart, MC);
        }
    }

    record ActualActualIcma() implements DayCountConvention {
        public static final ActualActualIcma INSTANCE = new ActualActualIcma();

        @Override
        public String code() {
            return "ACT/ACT_ICMA";
        }

        @Override
        public BigDecimal yearFraction(LocalDate start, LocalDate end, LocalDate refStart, LocalDate refEnd, int frequency) {
            validateDates(start, end);
            if (start.equals(end)) {
                return BigDecimal.ZERO;
            }
            if (refStart == null || refEnd == null || !refEnd.isAfter(refStart) || frequency <= 0) {
                return ActualActualIsda.INSTANCE.yearFraction(start, end, refStart, refEnd, frequency);
            }
            long accruedDays = ChronoUnit.DAYS.between(start, end);
            long periodDays = ChronoUnit.DAYS.between(refStart, refEnd);
            BigDecimal denominator = BigDecimal.valueOf(frequency).multiply(BigDecimal.valueOf(periodDays), MC);
            return BigDecimal.valueOf(accruedDays).divide(denominator, MC);
        }
    }

    record Thirty360Us() implements DayCountConvention {
        public static final Thirty360Us INSTANCE = new Thirty360Us();

        @Override
        public String code() {
            return "30/360_US";
        }

        @Override
        public BigDecimal yearFraction(LocalDate start, LocalDate end, LocalDate refStart, LocalDate refEnd, int frequency) {
            validateDates(start, end);
            int d1 = start.getDayOfMonth();
            int d2 = end.getDayOfMonth();

            if (isEndOfFebruary(start) && isEndOfFebruary(end)) {
                d2 = 30;
            }
            if (isEndOfFebruary(start)) {
                d1 = 30;
            }
            if (d2 == 31 && d1 >= 30) {
                d2 = 30;
            }
            if (d1 == 31) {
                d1 = 30;
            }
            return thirty360Fraction(start.getYear(), start.getMonthValue(), d1, end.getYear(), end.getMonthValue(), d2);
        }
    }

    record ThirtyE360() implements DayCountConvention {
        public static final ThirtyE360 INSTANCE = new ThirtyE360();

        @Override
        public String code() {
            return "30E/360";
        }

        @Override
        public BigDecimal yearFraction(LocalDate start, LocalDate end, LocalDate refStart, LocalDate refEnd, int frequency) {
            validateDates(start, end);
            int d1 = Math.min(start.getDayOfMonth(), 30);
            int d2 = Math.min(end.getDayOfMonth(), 30);
            return thirty360Fraction(start.getYear(), start.getMonthValue(), d1, end.getYear(), end.getMonthValue(), d2);
        }
    }
}
