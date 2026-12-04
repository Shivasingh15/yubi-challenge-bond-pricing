package com.yubi.pricing.core.model;

import java.math.BigDecimal;
import java.util.List;

/**
 * Immutable valuation and risk analytics output for a priced bond.
 */
public record PricingResult(
        String instrumentId,
        BigDecimal dirtyPrice,
        BigDecimal cleanPrice,
        BigDecimal accruedInterest,
        BigDecimal yieldToMaturity,
        BigDecimal macaulayDuration,
        BigDecimal modifiedDuration,
        BigDecimal convexity,
        BigDecimal dv01,
        String solverMethod,
        int solverIterations,
        List<CashFlow> schedule
) {
}
