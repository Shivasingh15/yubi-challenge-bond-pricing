package com.yubi.pricing.core.elasticity;

import java.math.BigDecimal;

/**
 * Single point on the yield/price demand sensitivity ladder.
 */
public record DemandSensitivityPoint(
        int yieldShockBps,
        BigDecimal yieldToMaturity,
        BigDecimal cleanPrice,
        BigDecimal dirtyPrice,
        BigDecimal quantityDemanded,
        BigDecimal grossProceeds,
        BigDecimal pointElasticity
) {
}
