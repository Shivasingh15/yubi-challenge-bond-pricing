package com.yubi.pricing.core.model;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Single scheduled cash flow generated from a bond term sheet.
 */
public record CashFlow(
        int periodIndex,
        LocalDate accrualStart,
        LocalDate accrualEnd,
        LocalDate unadjustedStart,
        LocalDate unadjustedEnd,
        LocalDate paymentDate,
        BigDecimal yearFraction,
        BigDecimal couponRate,
        BigDecimal couponAmount,
        BigDecimal principalAmount,
        BigDecimal totalAmount,
        BigDecimal remainingNotionalAfter,
        boolean stubPeriod,
        boolean offCyclePrincipalOnly
) {
}
