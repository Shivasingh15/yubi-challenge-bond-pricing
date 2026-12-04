package com.yubi.pricing.core.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;

/**
 * Defines a step-up or step-down coupon rate effective from {@code effectiveDate} (inclusive).
 */
public record CouponStep(LocalDate effectiveDate, BigDecimal annualRate) implements Comparable<CouponStep> {
    public CouponStep {
        Objects.requireNonNull(effectiveDate, "effectiveDate must not be null");
        Objects.requireNonNull(annualRate, "annualRate must not be null");
        if (annualRate.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("Coupon step rate cannot be negative: " + annualRate);
        }
    }

    @Override
    public int compareTo(CouponStep other) {
        return this.effectiveDate.compareTo(other.effectiveDate);
    }
}
