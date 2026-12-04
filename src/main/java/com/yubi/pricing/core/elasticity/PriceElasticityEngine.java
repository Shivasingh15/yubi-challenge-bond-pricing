package com.yubi.pricing.core.elasticity;

import com.yubi.pricing.core.engine.BondPricingEngine;
import com.yubi.pricing.core.model.BondTermSheet;
import com.yubi.pricing.core.model.MarketDataSnapshot;
import com.yubi.pricing.core.model.PricingResult;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Evaluates price elasticity of demand, arc elasticity, yield elasticity, and
 * market-clearing yield/price for institutional bond issuance without silent failure fallbacks.
 */
public final class PriceElasticityEngine {

    private static final int[] DEFAULT_SHOCKS_BPS = {-100, -50, -25, 0, 25, 50, 100};

    private final BondPricingEngine pricingEngine;

    public PriceElasticityEngine(BondPricingEngine pricingEngine) {
        this.pricingEngine = Objects.requireNonNull(pricingEngine, "pricingEngine must not be null");
    }

    public ElasticityAnalysisResult analyze(
            BondTermSheet termSheet,
            MarketDataSnapshot baseMarketData,
            ElasticityModel model,
            BigDecimal targetIssuanceQuantity
    ) {
        Objects.requireNonNull(termSheet, "termSheet must not be null");
        Objects.requireNonNull(baseMarketData, "baseMarketData must not be null");
        Objects.requireNonNull(model, "model must not be null");
        Objects.requireNonNull(targetIssuanceQuantity, "targetIssuanceQuantity must not be null");
        if (targetIssuanceQuantity.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("targetIssuanceQuantity must be positive");
        }

        PricingResult baseResult = pricingEngine.price(termSheet, baseMarketData);
        double refYield = baseResult.yieldToMaturity().doubleValue();
        double refClean = baseResult.cleanPrice().doubleValue();
        double refQty = model.quantityAtPrice(refClean);
        double pointEd = model.pointPriceElasticity(refClean);

        List<DemandSensitivityPoint> grid = new ArrayList<>(DEFAULT_SHOCKS_BPS.length);
        DemandSensitivityPoint lowShock = null;
        DemandSensitivityPoint highShock = null;

        for (int shockBps : DEFAULT_SHOCKS_BPS) {
            double shockedYield = Math.max(-0.50, refYield + shockBps / 10_000.0);
            PricingResult shocked = pricingEngine.price(
                    termSheet, MarketDataSnapshot.fromYield(baseMarketData.settlementDate(), shockedYield));
            double clean = shocked.cleanPrice().doubleValue();
            double qty = model.quantityAtPrice(clean);
            double proceeds = clean * qty;
            double ed = model.pointPriceElasticity(clean);

            DemandSensitivityPoint point = new DemandSensitivityPoint(
                    shockBps,
                    shocked.yieldToMaturity(),
                    shocked.cleanPrice(),
                    shocked.dirtyPrice(),
                    BigDecimal.valueOf(qty).setScale(4, RoundingMode.HALF_EVEN),
                    BigDecimal.valueOf(proceeds).setScale(2, RoundingMode.HALF_EVEN),
                    BigDecimal.valueOf(ed).setScale(6, RoundingMode.HALF_EVEN)
            );
            grid.add(point);
            if (shockBps == -25) {
                lowShock = point;
            } else if (shockBps == 25) {
                highShock = point;
            }
        }

        double arcEd = computeArcElasticity(lowShock, highShock);
        double yieldElasticity = computeYieldElasticity(lowShock, highShock);
        String regime = classifyRegime(pointEd);

        ClearingOutcome clearing = solveClearingPrice(
                termSheet, baseMarketData, model, targetIssuanceQuantity.doubleValue());

        double fillRatio = Math.min(1.0, clearing.clearingQty() / targetIssuanceQuantity.doubleValue());
        BigDecimal clearingCleanBd = clearing.clearingCleanPrice() != null
                ? BigDecimal.valueOf(clearing.clearingCleanPrice()).setScale(6, RoundingMode.HALF_EVEN)
                : null;
        BigDecimal clearingYieldBd = clearing.clearingYield() != null
                ? BigDecimal.valueOf(clearing.clearingYield()).setScale(8, RoundingMode.HALF_EVEN)
                : null;
        BigDecimal marginalCostBd = clearing.clearingYield() != null
                ? BigDecimal.valueOf((clearing.clearingYield() - refYield) * 10_000.0).setScale(4, RoundingMode.HALF_EVEN)
                : null;

        return new ElasticityAnalysisResult(
                termSheet.instrumentId(),
                baseResult.cleanPrice(),
                baseResult.yieldToMaturity(),
                BigDecimal.valueOf(refQty).setScale(4, RoundingMode.HALF_EVEN),
                BigDecimal.valueOf(pointEd).setScale(6, RoundingMode.HALF_EVEN),
                BigDecimal.valueOf(arcEd).setScale(6, RoundingMode.HALF_EVEN),
                BigDecimal.valueOf(yieldElasticity).setScale(6, RoundingMode.HALF_EVEN),
                regime,
                targetIssuanceQuantity.setScale(4, RoundingMode.HALF_EVEN),
                clearing.achieved(),
                clearing.status(),
                clearingCleanBd,
                clearingYieldBd,
                BigDecimal.valueOf(clearing.clearingQty()).setScale(4, RoundingMode.HALF_EVEN),
                BigDecimal.valueOf(fillRatio).setScale(6, RoundingMode.HALF_EVEN),
                marginalCostBd,
                List.copyOf(grid)
        );
    }

    private double computeArcElasticity(DemandSensitivityPoint p1, DemandSensitivityPoint p2) {
        if (p1 == null || p2 == null) {
            return 0.0;
        }
        double q1 = p1.quantityDemanded().doubleValue();
        double q2 = p2.quantityDemanded().doubleValue();
        double price1 = p1.cleanPrice().doubleValue();
        double price2 = p2.cleanPrice().doubleValue();
        double qMid = 0.5 * (q1 + q2);
        double pMid = 0.5 * (price1 + price2);
        if (qMid <= 0.0 || pMid <= 0.0 || Math.abs(price2 - price1) < 1e-12) {
            return 0.0;
        }
        return ((q2 - q1) / qMid) / ((price2 - price1) / pMid);
    }

    private double computeYieldElasticity(DemandSensitivityPoint p1, DemandSensitivityPoint p2) {
        if (p1 == null || p2 == null) {
            return 0.0;
        }
        double q1 = p1.quantityDemanded().doubleValue();
        double q2 = p2.quantityDemanded().doubleValue();
        double y1 = p1.yieldToMaturity().doubleValue();
        double y2 = p2.yieldToMaturity().doubleValue();
        double qMid = 0.5 * (q1 + q2);
        double yMid = 0.5 * (y1 + y2);
        if (qMid <= 0.0 || Math.abs(yMid) < 1e-12 || Math.abs(y2 - y1) < 1e-12) {
            return 0.0;
        }
        return ((q2 - q1) / qMid) / ((y2 - y1) / yMid);
    }

    private String classifyRegime(double pointEd) {
        double abs = Math.abs(pointEd);
        if (Math.abs(abs - 1.0) < 0.05) {
            return "UNIT_ELASTIC";
        }
        return abs > 1.0 ? "ELASTIC" : "INELASTIC";
    }

    private ClearingOutcome solveClearingPrice(
            BondTermSheet termSheet,
            MarketDataSnapshot baseMarketData,
            ElasticityModel model,
            double targetQty
    ) {
        return switch (model) {
            case ElasticityModel.ConstantElasticity ce -> {
                double ratio = targetQty / ce.baseQuantity().doubleValue();
                double clearingPrice = ce.basePrice().doubleValue()
                        * Math.pow(ratio, 1.0 / ce.elasticityCoefficient().doubleValue());
                yield resolvePriceOutcome(termSheet, baseMarketData, clearingPrice, model.quantityAtPrice(clearingPrice), true, "CLEARED");
            }
            case ElasticityModel.LinearDemand ld -> {
                double maxDemand = ld.interceptQuantity().doubleValue();
                if (targetQty > maxDemand) {
                    yield new ClearingOutcome(false, "UNREACHABLE_ISSUANCE_QUANTITY", null, null, maxDemand);
                }
                double clearingPrice = (targetQty - maxDemand) / ld.slopePerUnitPrice().doubleValue();
                if (clearingPrice <= 0.0) {
                    yield new ClearingOutcome(false, "UNREACHABLE_NON_POSITIVE_PRICE", null, null, maxDemand);
                }
                yield resolvePriceOutcome(termSheet, baseMarketData, clearingPrice, model.quantityAtPrice(clearingPrice), true, "CLEARED");
            }
            case ElasticityModel.OrderBookDemand ob -> {
                double cumQty = 0.0;
                double lastPrice = ob.bids().getLast().limitCleanPrice().doubleValue();
                boolean cleared = false;
                for (ElasticityModel.OrderBookDemand.OrderBid bid : ob.bids()) {
                    cumQty += bid.quantity().doubleValue();
                    lastPrice = bid.limitCleanPrice().doubleValue();
                    if (cumQty >= targetQty) {
                        cleared = true;
                        break;
                    }
                }
                double filledQty = model.quantityAtPrice(lastPrice);
                String status = cleared ? "CLEARED" : "INSUFFICIENT_ORDER_BOOK_DEPTH";
                yield resolvePriceOutcome(termSheet, baseMarketData, lastPrice, filledQty, cleared, status);
            }
        };
    }

    private ClearingOutcome resolvePriceOutcome(
            BondTermSheet termSheet,
            MarketDataSnapshot baseMarketData,
            double clearingPrice,
            double clearingQty,
            boolean capacitySatisfied,
            String statusIfSolved
    ) {
        if (!Double.isFinite(clearingPrice) || clearingPrice <= 0.0) {
            return new ClearingOutcome(false, "UNREACHABLE_CLEARING_PRICE", null, null, clearingQty);
        }
        try {
            PricingResult cleared = pricingEngine.price(
                    termSheet,
                    MarketDataSnapshot.fromCleanPrice(
                            baseMarketData.settlementDate(),
                            BigDecimal.valueOf(clearingPrice).setScale(6, RoundingMode.HALF_EVEN)
                    )
            );
            return new ClearingOutcome(
                    capacitySatisfied,
                    statusIfSolved,
                    clearingPrice,
                    cleared.yieldToMaturity().doubleValue(),
                    clearingQty
            );
        } catch (RuntimeException ex) {
            return new ClearingOutcome(false, "UNSOLVABLE_CLEARING_YIELD: " + ex.getMessage(), clearingPrice, null, clearingQty);
        }
    }

    private record ClearingOutcome(
            boolean achieved,
            String status,
            Double clearingCleanPrice,
            Double clearingYield,
            double clearingQty
    ) {
    }
}
