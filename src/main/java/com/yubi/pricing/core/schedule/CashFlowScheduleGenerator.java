package com.yubi.pricing.core.schedule;

import com.yubi.pricing.core.convention.CouponFrequency;
import com.yubi.pricing.core.convention.DayCountConvention;
import com.yubi.pricing.core.model.AmortizationStep;
import com.yubi.pricing.core.model.BondTermSheet;
import com.yubi.pricing.core.model.CashFlow;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Generates deterministic, convention-accurate cash-flow schedules from a {@link BondTermSheet},
 * handling regular periods, month-end preservation, short/long front and back stubs,
 * step-up coupons, on-cycle and off-cycle principal amortization, and business-day rolls.
 */
public final class CashFlowScheduleGenerator {

    private static final MathContext MC = MathContext.DECIMAL128;
    private static final int SCHEDULE_SCALE = 8;

    private CashFlowScheduleGenerator() {
    }

    public static List<CashFlow> generate(BondTermSheet termSheet) {
        if (termSheet.frequency() == CouponFrequency.ZERO) {
            return generateZeroCouponSchedule(termSheet);
        }

        List<LocalDate> unadjustedDates = buildUnadjustedDates(termSheet);
        int monthsPerPeriod = termSheet.frequency().monthsPerPeriod();
        int freq = termSheet.frequency().paymentsPerYear();

        List<CashFlow> schedule = new ArrayList<>();
        BigDecimal remainingNotional = termSheet.faceValue();
        List<AmortizationStep> amortSteps = termSheet.amortizationSchedule();
        int amortCursor = 0;
        int periodCounter = 0;

        for (int i = 0; i < unadjustedDates.size() - 1; i++) {
            LocalDate periodStart = unadjustedDates.get(i);
            LocalDate periodEnd = unadjustedDates.get(i + 1);
            boolean isFirst = (i == 0);
            boolean isLast = (i == unadjustedDates.size() - 2);
            boolean isStub = isStubPeriod(periodStart, periodEnd, monthsPerPeriod);

            BigDecimal couponRate = termSheet.effectiveCouponRate(periodEnd);
            BigDecimal periodCouponAccrued = BigDecimal.ZERO;
            LocalDate subStart = periodStart;

            // Emit independent principal-only cash flows on off-cycle amortization dates
            while (amortCursor < amortSteps.size() && amortSteps.get(amortCursor).paymentDate().isBefore(periodEnd)) {
                LocalDate amortDate = amortSteps.get(amortCursor).paymentDate();
                BigDecimal principalAtDate = BigDecimal.ZERO;
                while (amortCursor < amortSteps.size() && amortSteps.get(amortCursor).paymentDate().equals(amortDate)) {
                    principalAtDate = principalAtDate.add(amortSteps.get(amortCursor).principalAmount(), MC);
                    amortCursor++;
                }

                BigDecimal subYf = computeSubPeriodYearFraction(
                        termSheet.dayCount(), subStart, amortDate, periodStart, periodEnd,
                        monthsPerPeriod, freq, isFirst, isLast, isStub);
                periodCouponAccrued = periodCouponAccrued.add(
                        remainingNotional.multiply(couponRate, MC).multiply(subYf, MC), MC);

                principalAtDate = principalAtDate.setScale(SCHEDULE_SCALE, RoundingMode.HALF_EVEN);
                remainingNotional = remainingNotional.subtract(principalAtDate, MC).max(BigDecimal.ZERO);

                periodCounter++;
                LocalDate adjSubStart = adjustDate(termSheet, subStart, periodCounter == 1);
                LocalDate adjAmort = termSheet.calendar().adjust(amortDate, termSheet.businessDayConvention());
                schedule.add(new CashFlow(
                        periodCounter,
                        adjSubStart,
                        adjAmort,
                        subStart,
                        amortDate,
                        adjAmort,
                        subYf,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO.setScale(SCHEDULE_SCALE, RoundingMode.HALF_EVEN),
                        principalAtDate,
                        principalAtDate,
                        remainingNotional.setScale(SCHEDULE_SCALE, RoundingMode.HALF_EVEN),
                        false,
                        true
                ));
                subStart = amortDate;
            }

            BigDecimal tailYf = computeSubPeriodYearFraction(
                    termSheet.dayCount(), subStart, periodEnd, periodStart, periodEnd,
                    monthsPerPeriod, freq, isFirst, isLast, isStub);
            periodCouponAccrued = periodCouponAccrued.add(
                    remainingNotional.multiply(couponRate, MC).multiply(tailYf, MC), MC);

            BigDecimal principalPayment = BigDecimal.ZERO;
            while (amortCursor < amortSteps.size() && amortSteps.get(amortCursor).paymentDate().equals(periodEnd)) {
                principalPayment = principalPayment.add(amortSteps.get(amortCursor).principalAmount(), MC);
                amortCursor++;
            }
            if (isLast) {
                while (amortCursor < amortSteps.size()) {
                    principalPayment = principalPayment.add(amortSteps.get(amortCursor).principalAmount(), MC);
                    amortCursor++;
                }
                BigDecimal residual = remainingNotional.subtract(principalPayment, MC);
                if (residual.compareTo(BigDecimal.ZERO) > 0) {
                    principalPayment = principalPayment.add(residual, MC);
                } else {
                    principalPayment = remainingNotional;
                }
            }

            principalPayment = principalPayment.setScale(SCHEDULE_SCALE, RoundingMode.HALF_EVEN);
            BigDecimal couponAmount = periodCouponAccrued.setScale(SCHEDULE_SCALE, RoundingMode.HALF_EVEN);
            remainingNotional = remainingNotional.subtract(principalPayment, MC).max(BigDecimal.ZERO);
            BigDecimal totalAmount = couponAmount.add(principalPayment, MC).setScale(SCHEDULE_SCALE, RoundingMode.HALF_EVEN);

            periodCounter++;
            LocalDate adjSubStart = adjustDate(termSheet, subStart, periodCounter == 1);
            LocalDate adjEnd = termSheet.calendar().adjust(periodEnd, termSheet.businessDayConvention());
            schedule.add(new CashFlow(
                    periodCounter,
                    adjSubStart,
                    adjEnd,
                    subStart,
                    periodEnd,
                    adjEnd,
                    tailYf,
                    couponRate,
                    couponAmount,
                    principalPayment,
                    totalAmount,
                    remainingNotional.setScale(SCHEDULE_SCALE, RoundingMode.HALF_EVEN),
                    isStub,
                    false
            ));
        }

        return Collections.unmodifiableList(schedule);
    }

    /**
     * Computes exact ICMA-aware year fraction for any interval {@code [subStart, subEnd]}
     * inside an enclosing coupon period {@code [periodStart, periodEnd]}.
     */
    public static BigDecimal computeSubPeriodYearFraction(
            DayCountConvention dayCount,
            LocalDate subStart,
            LocalDate subEnd,
            LocalDate periodStart,
            LocalDate periodEnd,
            int monthsPerPeriod,
            int frequency,
            boolean isFirst,
            boolean isLast,
            boolean isStub
    ) {
        if (!(dayCount instanceof DayCountConvention.ActualActualIcma)) {
            return dayCount.yearFraction(subStart, subEnd, periodStart, periodEnd, frequency);
        }
        if (frequency <= 0 || monthsPerPeriod <= 0) {
            return DayCountConvention.icmaBackwardYearFraction(subStart, subEnd, periodEnd, 12, 1);
        }
        if (!isStub) {
            return dayCount.yearFraction(subStart, subEnd, periodStart, periodEnd, frequency);
        }
        if (isFirst) {
            return DayCountConvention.icmaBackwardYearFraction(subStart, subEnd, periodEnd, monthsPerPeriod, frequency);
        }
        if (isLast) {
            return DayCountConvention.icmaForwardYearFraction(subStart, subEnd, periodStart, monthsPerPeriod, frequency);
        }
        return dayCount.yearFraction(subStart, subEnd, periodStart, periodEnd, frequency);
    }

    private static List<CashFlow> generateZeroCouponSchedule(BondTermSheet termSheet) {
        LocalDate issue = termSheet.issueDate();
        LocalDate maturity = termSheet.maturityDate();
        List<AmortizationStep> amortSteps = termSheet.amortizationSchedule();

        List<CashFlow> schedule = new ArrayList<>();
        BigDecimal remainingNotional = termSheet.faceValue();
        LocalDate cursor = issue;
        int idx = 0;

        int i = 0;
        while (i < amortSteps.size() && amortSteps.get(i).paymentDate().isBefore(maturity)) {
            LocalDate amortDate = amortSteps.get(i).paymentDate();
            BigDecimal principalAtDate = BigDecimal.ZERO;
            while (i < amortSteps.size() && amortSteps.get(i).paymentDate().equals(amortDate)) {
                principalAtDate = principalAtDate.add(amortSteps.get(i).principalAmount(), MC);
                i++;
            }
            principalAtDate = principalAtDate.setScale(SCHEDULE_SCALE, RoundingMode.HALF_EVEN);
            remainingNotional = remainingNotional.subtract(principalAtDate, MC).max(BigDecimal.ZERO);

            idx++;
            BigDecimal yf = computeSubPeriodYearFraction(
                    termSheet.dayCount(), cursor, amortDate, issue, maturity, 12, 1, true, false, true);
            LocalDate adjPay = termSheet.calendar().adjust(amortDate, termSheet.businessDayConvention());
            schedule.add(new CashFlow(
                    idx,
                    adjustDate(termSheet, cursor, idx == 1),
                    adjPay,
                    cursor,
                    amortDate,
                    adjPay,
                    yf,
                    BigDecimal.ZERO,
                    BigDecimal.ZERO.setScale(SCHEDULE_SCALE, RoundingMode.HALF_EVEN),
                    principalAtDate,
                    principalAtDate,
                    remainingNotional.setScale(SCHEDULE_SCALE, RoundingMode.HALF_EVEN),
                    false,
                    true
            ));
            cursor = amortDate;
        }

        idx++;
        BigDecimal finalPrincipal = remainingNotional.setScale(SCHEDULE_SCALE, RoundingMode.HALF_EVEN);
        BigDecimal yf = computeSubPeriodYearFraction(
                termSheet.dayCount(), cursor, maturity, issue, maturity, 12, 1, true, false, true);
        LocalDate payDate = termSheet.calendar().adjust(maturity, termSheet.businessDayConvention());
        schedule.add(new CashFlow(
                idx,
                adjustDate(termSheet, cursor, idx == 1),
                payDate,
                cursor,
                maturity,
                payDate,
                yf,
                BigDecimal.ZERO,
                BigDecimal.ZERO.setScale(SCHEDULE_SCALE, RoundingMode.HALF_EVEN),
                finalPrincipal,
                finalPrincipal,
                BigDecimal.ZERO.setScale(SCHEDULE_SCALE, RoundingMode.HALF_EVEN),
                false,
                false
        ));
        return Collections.unmodifiableList(schedule);
    }

    private static List<LocalDate> buildUnadjustedDates(BondTermSheet termSheet) {
        LocalDate issue = termSheet.issueDate();
        LocalDate maturity = termSheet.maturityDate();
        int stepMonths = termSheet.frequency().monthsPerPeriod();

        LocalDate firstCoupon = termSheet.firstCouponDate();
        LocalDate penultimate = termSheet.penultimateCouponDate();

        if (firstCoupon != null) {
            boolean preserveEom = isEndOfMonth(firstCoupon) && isEndOfMonth(maturity);
            List<LocalDate> dates = new ArrayList<>();
            dates.add(issue);
            LocalDate anchorEnd = penultimate != null ? penultimate : maturity;
            LocalDate cursor = firstCoupon;
            int step = 0;
            while (cursor.isBefore(anchorEnd)) {
                dates.add(cursor);
                step++;
                cursor = stepMonths(firstCoupon, (long) step * stepMonths, preserveEom);
            }
            if (!dates.getLast().equals(anchorEnd)) {
                dates.add(anchorEnd);
            }
            if (!dates.getLast().equals(maturity)) {
                dates.add(maturity);
            }
            return dates;
        }

        LocalDate anchor = penultimate != null ? penultimate : maturity;
        boolean preserveEom = isEndOfMonth(anchor) && isEndOfMonth(issue);
        List<LocalDate> backward = new ArrayList<>();
        if (penultimate != null) {
            backward.add(maturity);
        }
        LocalDate cursor = anchor;
        int step = 0;
        while (cursor.isAfter(issue)) {
            backward.add(cursor);
            step++;
            cursor = stepMonths(anchor, -(long) step * stepMonths, preserveEom);
        }
        backward.add(issue);
        Collections.reverse(backward);
        return backward;
    }

    private static boolean isStubPeriod(LocalDate start, LocalDate end, int monthsPerPeriod) {
        boolean eomBoth = isEndOfMonth(start) && isEndOfMonth(end);
        LocalDate expectedRegularEnd = stepMonths(start, monthsPerPeriod, eomBoth);
        return !expectedRegularEnd.equals(end);
    }

    private static boolean isEndOfMonth(LocalDate date) {
        return date.getDayOfMonth() == date.lengthOfMonth();
    }

    private static LocalDate stepMonths(LocalDate anchor, long monthsOffset, boolean preserveEom) {
        LocalDate shifted = anchor.plusMonths(monthsOffset);
        return preserveEom ? shifted.withDayOfMonth(shifted.lengthOfMonth()) : shifted;
    }

    private static LocalDate adjustDate(BondTermSheet termSheet, LocalDate date, boolean isIssueStart) {
        return isIssueStart ? date : termSheet.calendar().adjust(date, termSheet.businessDayConvention());
    }
}
