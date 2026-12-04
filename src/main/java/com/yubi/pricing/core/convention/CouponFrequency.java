package com.yubi.pricing.core.convention;

/**
 * Supported coupon payment frequencies per annum.
 */
public enum CouponFrequency {
    ZERO(0, 0),
    ANNUAL(1, 12),
    SEMI_ANNUAL(2, 6),
    QUARTERLY(4, 3),
    MONTHLY(12, 1);

    private final int paymentsPerYear;
    private final int monthsPerPeriod;

    CouponFrequency(int paymentsPerYear, int monthsPerPeriod) {
        this.paymentsPerYear = paymentsPerYear;
        this.monthsPerPeriod = monthsPerPeriod;
    }

    public int paymentsPerYear() {
        return paymentsPerYear;
    }

    public int monthsPerPeriod() {
        return monthsPerPeriod;
    }
}
