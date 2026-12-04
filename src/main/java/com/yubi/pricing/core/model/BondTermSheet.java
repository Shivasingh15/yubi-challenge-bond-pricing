package com.yubi.pricing.core.model;

import com.yubi.pricing.core.convention.BusinessDayConvention;
import com.yubi.pricing.core.convention.CouponFrequency;
import com.yubi.pricing.core.convention.DayCountConvention;
import com.yubi.pricing.core.convention.HolidayCalendar;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Immutable fixed-income term-sheet specification supporting bullet, zero-coupon,
 * step-up/step-down, amortizing/sinkable, stub-period, and ex-dividend conventions.
 */
public record BondTermSheet(
        String instrumentId,
        BigDecimal faceValue,
        LocalDate issueDate,
        LocalDate maturityDate,
        BigDecimal couponRate,
        CouponFrequency frequency,
        DayCountConvention dayCount,
        BusinessDayConvention businessDayConvention,
        HolidayCalendar calendar,
        LocalDate firstCouponDate,
        LocalDate penultimateCouponDate,
        int exDividendDays,
        List<CouponStep> couponSteps,
        List<AmortizationStep> amortizationSchedule
) {
    public BondTermSheet {
        if (instrumentId == null || instrumentId.isBlank()) {
            throw new IllegalArgumentException("instrumentId must not be blank");
        }
        Objects.requireNonNull(faceValue, "faceValue must not be null");
        if (faceValue.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("faceValue must be positive");
        }
        Objects.requireNonNull(issueDate, "issueDate must not be null");
        Objects.requireNonNull(maturityDate, "maturityDate must not be null");
        if (!maturityDate.isAfter(issueDate)) {
            throw new IllegalArgumentException("maturityDate must be strictly after issueDate");
        }
        Objects.requireNonNull(couponRate, "couponRate must not be null");
        if (couponRate.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("couponRate cannot be negative");
        }
        Objects.requireNonNull(frequency, "frequency must not be null");
        Objects.requireNonNull(dayCount, "dayCount must not be null");
        businessDayConvention = businessDayConvention == null ? BusinessDayConvention.MODIFIED_FOLLOWING : businessDayConvention;
        calendar = calendar == null ? HolidayCalendar.weekendOnly() : calendar;

        if (firstCouponDate != null && (!firstCouponDate.isAfter(issueDate) || firstCouponDate.isAfter(maturityDate))) {
            throw new IllegalArgumentException("firstCouponDate must be in (issueDate, maturityDate]");
        }
        if (penultimateCouponDate != null && (!penultimateCouponDate.isAfter(issueDate) || !penultimateCouponDate.isBefore(maturityDate))) {
            throw new IllegalArgumentException("penultimateCouponDate must be in (issueDate, maturityDate)");
        }
        if (firstCouponDate != null && penultimateCouponDate != null && firstCouponDate.isAfter(penultimateCouponDate)) {
            throw new IllegalArgumentException("firstCouponDate cannot be after penultimateCouponDate");
        }
        if (exDividendDays < 0 || exDividendDays > 60) {
            throw new IllegalArgumentException("exDividendDays must be in [0, 60]");
        }

        couponSteps = couponSteps == null ? List.of() : couponSteps.stream()
                .sorted(Comparator.naturalOrder())
                .toList();
        amortizationSchedule = amortizationSchedule == null ? List.of() : amortizationSchedule.stream()
                .sorted(Comparator.naturalOrder())
                .toList();

        BigDecimal totalAmortized = amortizationSchedule.stream()
                .map(AmortizationStep::principalAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (totalAmortized.compareTo(faceValue) > 0) {
            throw new IllegalArgumentException("Total scheduled amortization (" + totalAmortized + ") exceeds faceValue (" + faceValue + ")");
        }
        for (AmortizationStep step : amortizationSchedule) {
            if (!step.paymentDate().isAfter(issueDate) || step.paymentDate().isAfter(maturityDate)) {
                throw new IllegalArgumentException("Amortization date must fall in (issueDate, maturityDate]: " + step.paymentDate());
            }
        }
    }

    /**
     * Resolves the applicable annual coupon rate for a period ending on {@code periodDate}.
     */
    public BigDecimal effectiveCouponRate(LocalDate periodDate) {
        if (frequency == CouponFrequency.ZERO) {
            return BigDecimal.ZERO;
        }
        BigDecimal rate = couponRate;
        for (CouponStep step : couponSteps) {
            if (!step.effectiveDate().isAfter(periodDate)) {
                rate = step.annualRate();
            } else {
                break;
            }
        }
        return rate;
    }

    public static Builder builder(String instrumentId) {
        return new Builder(instrumentId);
    }

    public static final class Builder {
        private final String instrumentId;
        private BigDecimal faceValue = BigDecimal.valueOf(1000);
        private LocalDate issueDate;
        private LocalDate maturityDate;
        private BigDecimal couponRate = BigDecimal.ZERO;
        private CouponFrequency frequency = CouponFrequency.SEMI_ANNUAL;
        private DayCountConvention dayCount = DayCountConvention.ActualActualIcma.INSTANCE;
        private BusinessDayConvention businessDayConvention = BusinessDayConvention.MODIFIED_FOLLOWING;
        private HolidayCalendar calendar = HolidayCalendar.weekendOnly();
        private LocalDate firstCouponDate;
        private LocalDate penultimateCouponDate;
        private int exDividendDays;
        private final List<CouponStep> couponSteps = new ArrayList<>();
        private final List<AmortizationStep> amortizationSchedule = new ArrayList<>();

        private Builder(String instrumentId) {
            this.instrumentId = instrumentId;
        }

        public Builder faceValue(BigDecimal faceValue) {
            this.faceValue = faceValue;
            return this;
        }

        public Builder faceValue(double faceValue) {
            this.faceValue = BigDecimal.valueOf(faceValue);
            return this;
        }

        public Builder issueDate(LocalDate issueDate) {
            this.issueDate = issueDate;
            return this;
        }

        public Builder maturityDate(LocalDate maturityDate) {
            this.maturityDate = maturityDate;
            return this;
        }

        public Builder couponRate(BigDecimal couponRate) {
            this.couponRate = couponRate;
            return this;
        }

        public Builder couponRate(double couponRate) {
            this.couponRate = BigDecimal.valueOf(couponRate);
            return this;
        }

        public Builder frequency(CouponFrequency frequency) {
            this.frequency = frequency;
            return this;
        }

        public Builder dayCount(DayCountConvention dayCount) {
            this.dayCount = dayCount;
            return this;
        }

        public Builder businessDayConvention(BusinessDayConvention businessDayConvention) {
            this.businessDayConvention = businessDayConvention;
            return this;
        }

        public Builder calendar(HolidayCalendar calendar) {
            this.calendar = calendar;
            return this;
        }

        public Builder firstCouponDate(LocalDate firstCouponDate) {
            this.firstCouponDate = firstCouponDate;
            return this;
        }

        public Builder penultimateCouponDate(LocalDate penultimateCouponDate) {
            this.penultimateCouponDate = penultimateCouponDate;
            return this;
        }

        public Builder exDividendDays(int exDividendDays) {
            this.exDividendDays = exDividendDays;
            return this;
        }

        public Builder couponSteps(List<CouponStep> steps) {
            this.couponSteps.clear();
            if (steps != null) {
                this.couponSteps.addAll(steps);
            }
            return this;
        }

        public Builder amortizationSchedule(List<AmortizationStep> schedule) {
            this.amortizationSchedule.clear();
            if (schedule != null) {
                this.amortizationSchedule.addAll(schedule);
            }
            return this;
        }

        public BondTermSheet build() {
            return new BondTermSheet(
                    instrumentId,
                    faceValue,
                    issueDate,
                    maturityDate,
                    couponRate,
                    frequency,
                    dayCount,
                    businessDayConvention,
                    calendar,
                    firstCouponDate,
                    penultimateCouponDate,
                    exDividendDays,
                    couponSteps,
                    amortizationSchedule
            );
        }
    }
}
