package com.yubi.pricing.core.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;

/**
 * Immutable market data input for deterministic valuation on a given {@code settlementDate}.
 * Supports pricing either from a {@link YieldCurve} (plus optional credit spread in bps)
 * or solving implied YTM from a quoted clean/dirty market price.
 */
public record MarketDataSnapshot(
        LocalDate settlementDate,
        YieldCurve yieldCurve,
        BigDecimal creditSpreadBps,
        BigDecimal quotedCleanPrice,
        BigDecimal quotedDirtyPrice
) {
    public MarketDataSnapshot {
        Objects.requireNonNull(settlementDate, "settlementDate must not be null");
        creditSpreadBps = creditSpreadBps == null ? BigDecimal.ZERO : creditSpreadBps;
        int suppliedInputs = (yieldCurve != null ? 1 : 0)
                + (quotedCleanPrice != null ? 1 : 0)
                + (quotedDirtyPrice != null ? 1 : 0);
        if (suppliedInputs != 1) {
            throw new IllegalArgumentException(
                    "Exactly one valuation input must be supplied (yieldCurve, quotedCleanPrice, or quotedDirtyPrice)");
        }
        if (yieldCurve == null && creditSpreadBps.compareTo(BigDecimal.ZERO) != 0) {
            throw new IllegalArgumentException("creditSpreadBps requires a yieldCurve");
        }
        if (quotedCleanPrice != null && quotedCleanPrice.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("quotedCleanPrice must be positive");
        }
        if (quotedDirtyPrice != null && quotedDirtyPrice.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("quotedDirtyPrice must be positive");
        }
    }

    public static MarketDataSnapshot fromYield(LocalDate settlementDate, double annualYield) {
        return new MarketDataSnapshot(settlementDate, YieldCurve.flat(annualYield), BigDecimal.ZERO, null, null);
    }

    public static MarketDataSnapshot fromCurve(LocalDate settlementDate, YieldCurve curve, BigDecimal creditSpreadBps) {
        return new MarketDataSnapshot(settlementDate, curve, creditSpreadBps, null, null);
    }

    public static MarketDataSnapshot fromCleanPrice(LocalDate settlementDate, BigDecimal cleanPrice) {
        return new MarketDataSnapshot(settlementDate, null, BigDecimal.ZERO, cleanPrice, null);
    }

    public static MarketDataSnapshot fromDirtyPrice(LocalDate settlementDate, BigDecimal dirtyPrice) {
        return new MarketDataSnapshot(settlementDate, null, BigDecimal.ZERO, null, dirtyPrice);
    }
}
