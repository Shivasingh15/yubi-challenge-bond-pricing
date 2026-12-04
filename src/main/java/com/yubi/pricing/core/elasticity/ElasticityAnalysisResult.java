package com.yubi.pricing.core.elasticity;

import java.math.BigDecimal;
import java.util.List;

/**
 * Complete price elasticity and primary-issuance clearing analysis output.
 */
public record ElasticityAnalysisResult(
        String instrumentId,
        BigDecimal referenceCleanPrice,
        BigDecimal referenceYield,
        BigDecimal referenceQuantity,
        BigDecimal pointPriceElasticity,
        BigDecimal arcPriceElasticity,
        BigDecimal yieldElasticity,
        String elasticityRegime,
        BigDecimal targetIssuanceQuantity,
        boolean clearingAchieved,
        String clearingStatus,
        BigDecimal clearingCleanPrice,
        BigDecimal clearingYield,
        BigDecimal clearingQuantity,
        BigDecimal fillRatio,
        BigDecimal marginalFundingCostBps,
        List<DemandSensitivityPoint> sensitivityGrid
) {
}
