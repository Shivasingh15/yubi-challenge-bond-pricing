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
 * handling regular periods, short/long front and back stubs, step-up coupons,
 * amortizing principal schedules, and business-day roll adjustments.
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

        List<CashFlow> schedule = new ArrayList<>(unadjustedDates.size() - 1);
        BigDecimal remainingNotional = termSheet.faceValue();
        List<AmortizationStep> amortSteps = termSheet.amortizationSchedule();
        int amortCursor = 0;

        for (int i = 0; i < unadjustedDates.size() - 1; i++) {
            LocalDate unadjStart = unadjustedDates.get(i);
            LocalDate unadjEnd = unadjustedDates.get(i + 1);
            boolean isFirst = (i == 0);
            boolean isLast = (i == unadjustedDates.size() - 2);

            LocalDate expectedRegularEnd = unadjStart.plusMonths(monthsPerPeriod);
            boolean isStub = !expectedRegularEnd.equals(unadjEnd);

            LocalDate adjStart = isFirst
                    ? unadjStart
                    : termSheet.calendar().adjust(unadjStart, termSheet.businessDayConvention());
            LocalDate adjEnd = termSheet.calendar().adjust(unadjEnd, termSheet.businessDayConvention());

            BigDecimal yearFraction = computePeriodYearFraction(
                    termSheet.dayCount(), unadjStart, unadjEnd, monthsPerPeriod, freq, isFirst, isLast, isStub);

            BigDecimal couponRate = termSheet.effectiveCouponRate(unadjEnd);
            BigDecimal couponAmount = remainingNotional
                    .multiply(couponRate, MC)
                    .multiply(yearFraction, MC)
                    .setScale(SCHEDULE_SCALE, RoundingMode.HALF_EVEN);

            BigDecimal principalPayment = BigDecimal.ZERO;
            while (amortCursor < amortSteps.size() && !amortSteps.get(amortCursor).paymentDate().isAfter(unadjEnd)) {
                principalPayment = principalPayment.add(amortSteps.get(amortCursor).principalAmount(), MC);
                amortCursor++;
            }
            if (isLast) {
                while (amortCursor < amortSteps.size()) {
                    principalPayment = principalPayment.add(amortSteps.get(amortCursor).principalAmount(), MC);
                    amortCursor++;
                }
                BigDecimal scheduledSoFar = remainingNotional.subtract(principalPayment, MC);
                if (scheduledSoFar.compareTo(BigDecimal.ZERO) > 0) {
                    principalPayment = principalPayment.add(scheduledSoFar, MC);
                } else {
                    principalPayment = remainingNotional;
                }
            }

            principalPayment = principalPayment.setScale(SCHEDULE_SCALE, RoundingMode.HALF_EVEN);
            remainingNotional = remainingNotional.subtract(principalPayment, MC).max(BigDecimal.ZERO);
            BigDecimal totalAmount = couponAmount.add(principalPayment, MC).setScale(SCHEDULE_SCALE, RoundingMode.HALF_EVEN);

            schedule.add(new CashFlow(
                    i + 1,
                    adjStart,
                    adjEnd,
                    unadjStart,
                    unadjEnd,
                    adjEnd,
                    yearFraction,
                    couponRate,
                    couponAmount,
                    principalPayment,
                    totalAmount,
                    remainingNotional.setScale(SCHEDULE_SCALE, RoundingMode.HALF_EVEN),
                    isStub
            ));
        }

        return Collections.unmodifiableList(schedule);
    }

    private static List<CashFlow> generateZeroCouponSchedule(BondTermSheet termSheet) {
        LocalDate issue = termSheet.issueDate();
        LocalDate maturity = termSheet.maturityDate();
        LocalDate payDate = termSheet.calendar().adjust(maturity, termSheet.businessDayConvention());
        BigDecimal yf = termSheet.dayCount().yearFraction(issue, maturity, issue, maturity, 1);
        BigDecimal face = termSheet.faceValue().setScale(SCHEDULE_SCALE, RoundingMode.HALF_EVEN);
        return List.of(new CashFlow(
                1,
                issue,
                payDate,
                issue,
                maturity,
                payDate,
                yf,
                BigDecimal.ZERO,
                BigDecimal.ZERO.setScale(SCHEDULE_SCALE, RoundingMode.HALF_EVEN),
                face,
                face,
                BigDecimal.ZERO.setScale(SCHEDULE_SCALE, RoundingMode.HALF_EVEN),
                false
        ));
    }

    private static List<LocalDate> buildUnadjustedDates(BondTermSheet termSheet) {
        LocalDate issue = termSheet.issueDate();
        LocalDate maturity = termSheet.maturityDate();
        int stepMonths = termSheet.frequency().monthsPerPeriod();

        LocalDate firstCoupon = termSheet.firstCouponDate();
        LocalDate penultimate = termSheet.penultimateCouponDate();

        List<LocalDate> dates = new ArrayList<>();
        if (firstCoupon != null) {
            dates.add(issue);
            LocalDate anchorEnd = penultimate != null ? penultimate : maturity;
            LocalDate cursor = firstCoupon;
            int step = 0;
            while (cursor.isBefore(anchorEnd)) {
                dates.add(cursor);
                step++;
                cursor = firstCoupon.plusMonths((long) step * stepMonths);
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
        List<LocalDate> backward = new ArrayList<>();
        if (penultimate != null) {
            backward.add(maturity);
        }
        LocalDate cursor = anchor;
        int step = 0;
        while (cursor.isAfter(issue)) {
            backward.add(cursor);
            step++;
            cursor = anchor.minusMonths((long) step * stepMonths);
        }
        backward.add(issue);
        Collections.reverse(backward);
        return backward;
    }

    /**
     * Handles ICMA notional reference periods for both short and long stub periods.
     */
    private static BigDecimal computePeriodYearFraction(
            DayCountConvention dayCount,
            LocalDate start,
            LocalDate end,
            int monthsPerPeriod,
            int frequency,
            boolean isFirst,
            boolean isLast,
            boolean isStub
    ) {
        if (!isStub || !(dayCount instanceof DayCountConvention.ActualActualIcma)) {
            return dayCount.yearFraction(start, end, start, end, frequency);
        }

        if (isFirst) {
            LocalDate notionalStart = end.minusMonths(monthsPerPeriod);
            if (!start.isBefore(notionalStart)) {
                return dayCount.yearFraction(start, end, notionalStart, end, frequency);
            }
            // Long first stub: split at notionalStart
            LocalDate priorNotionalStart = notionalStart.minusMonths(monthsPerPeriod);
            BigDecimal firstSub = dayCount.yearFraction(start, notionalStart, priorNotionalStart, notionalStart, frequency);
            BigDecimal secondSub = dayCount.yearFraction(notionalStart, end, notionalStart, end, frequency);
            return firstSub.add(secondSub, MC);
        }

        if (isLast) {
            LocalDate notionalEnd = start.plusMonths(monthsPerPeriod);
            if (!end.isAfter(notionalEnd)) {
                return dayCount.yearFraction(start, end, start, notionalEnd, frequency);
            }
            // Long last stub: split at notionalEnd
            LocalDate nextNotionalEnd = notionalEnd.plusMonths(monthsPerPeriod);
            BigDecimal firstSub = dayCount.yearFraction(start, notionalEnd, start, notionalEnd, frequency);
            BigDecimal secondSub = dayCount.yearFraction(notionalEnd, end, notionalEnd, nextNotionalEnd, frequency);
            return firstSub.add(secondSub, MC);
        }

        return dayCount.yearFraction(start, end, start, end, frequency);
    }
}
