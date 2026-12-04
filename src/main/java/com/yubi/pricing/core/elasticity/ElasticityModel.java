package com.yubi.pricing.core.elasticity;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Models institutional investor demand response to bond price and yield movements.
 */
public sealed interface ElasticityModel
        permits ElasticityModel.ConstantElasticity,
                ElasticityModel.LinearDemand,
                ElasticityModel.OrderBookDemand {

    double quantityAtPrice(double cleanPrice);

    double pointPriceElasticity(double cleanPrice);

    /**
     * Iso-elastic demand curve: Q(P) = Q0 * (P / P0)^E_d, where E_d < 0 for normal fixed-income demand.
     */
    record ConstantElasticity(
            BigDecimal basePrice,
            BigDecimal baseQuantity,
            BigDecimal elasticityCoefficient
    ) implements ElasticityModel {

        public ConstantElasticity {
            Objects.requireNonNull(basePrice, "basePrice must not be null");
            Objects.requireNonNull(baseQuantity, "baseQuantity must not be null");
            Objects.requireNonNull(elasticityCoefficient, "elasticityCoefficient must not be null");
            if (basePrice.compareTo(BigDecimal.ZERO) <= 0 || baseQuantity.compareTo(BigDecimal.ZERO) <= 0) {
                throw new IllegalArgumentException("basePrice and baseQuantity must be positive");
            }
            if (elasticityCoefficient.compareTo(BigDecimal.ZERO) >= 0) {
                throw new IllegalArgumentException("elasticityCoefficient must be negative for downward-sloping demand");
            }
        }

        @Override
        public double quantityAtPrice(double cleanPrice) {
            if (cleanPrice <= 0.0) {
                return 0.0;
            }
            double ratio = cleanPrice / basePrice.doubleValue();
            return baseQuantity.doubleValue() * Math.pow(ratio, elasticityCoefficient.doubleValue());
        }

        @Override
        public double pointPriceElasticity(double cleanPrice) {
            return elasticityCoefficient.doubleValue();
        }
    }

    /**
     * Linear demand schedule: Q(P) = max(0, intercept + slope * P), with slope < 0.
     */
    record LinearDemand(
            BigDecimal interceptQuantity,
            BigDecimal slopePerUnitPrice
    ) implements ElasticityModel {

        public LinearDemand {
            Objects.requireNonNull(interceptQuantity, "interceptQuantity must not be null");
            Objects.requireNonNull(slopePerUnitPrice, "slopePerUnitPrice must not be null");
            if (interceptQuantity.compareTo(BigDecimal.ZERO) <= 0) {
                throw new IllegalArgumentException("interceptQuantity must be positive");
            }
            if (slopePerUnitPrice.compareTo(BigDecimal.ZERO) >= 0) {
                throw new IllegalArgumentException("slopePerUnitPrice must be strictly negative");
            }
        }

        @Override
        public double quantityAtPrice(double cleanPrice) {
            return Math.max(0.0, interceptQuantity.doubleValue() + slopePerUnitPrice.doubleValue() * cleanPrice);
        }

        @Override
        public double pointPriceElasticity(double cleanPrice) {
            double q = quantityAtPrice(cleanPrice);
            if (q <= 0.0) {
                return 0.0;
            }
            return slopePerUnitPrice.doubleValue() * (cleanPrice / q);
        }
    }

    /**
     * Empirical institutional order book: cumulative demand is the sum of all bid quantities
     * whose limit clean price is >= the clearing price.
     */
    record OrderBookDemand(List<OrderBid> bids) implements ElasticityModel {

        public record OrderBid(String investorId, BigDecimal limitCleanPrice, BigDecimal quantity) {
            public OrderBid {
                if (investorId == null || investorId.isBlank()) {
                    throw new IllegalArgumentException("investorId must not be blank");
                }
                Objects.requireNonNull(limitCleanPrice, "limitCleanPrice must not be null");
                Objects.requireNonNull(quantity, "quantity must not be null");
                if (limitCleanPrice.compareTo(BigDecimal.ZERO) <= 0 || quantity.compareTo(BigDecimal.ZERO) <= 0) {
                    throw new IllegalArgumentException("limitCleanPrice and quantity must be positive");
                }
            }
        }

        public OrderBookDemand {
            Objects.requireNonNull(bids, "bids must not be null");
            if (bids.isEmpty()) {
                throw new IllegalArgumentException("OrderBookDemand requires at least one OrderBid");
            }
            bids = bids.stream()
                    .sorted(Comparator.comparing(OrderBid::limitCleanPrice).reversed())
                    .toList();
        }

        @Override
        public double quantityAtPrice(double cleanPrice) {
            double total = 0.0;
            for (OrderBid bid : bids) {
                if (bid.limitCleanPrice().doubleValue() >= cleanPrice - 1e-9) {
                    total += bid.quantity().doubleValue();
                }
            }
            return total;
        }

        @Override
        public double pointPriceElasticity(double cleanPrice) {
            double delta = Math.max(0.25, cleanPrice * 0.005);
            double qLow = quantityAtPrice(cleanPrice - delta);
            double qHigh = quantityAtPrice(cleanPrice + delta);
            double qMid = 0.5 * (qLow + qHigh);
            if (qMid <= 0.0) {
                return 0.0;
            }
            double pLow = cleanPrice - delta;
            double pHigh = cleanPrice + delta;
            return ((qHigh - qLow) / qMid) / ((pHigh - pLow) / cleanPrice);
        }
    }
}
