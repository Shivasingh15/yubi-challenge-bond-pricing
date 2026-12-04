package com.yubi.pricing.core.batch;

import com.yubi.pricing.core.model.BondTermSheet;
import com.yubi.pricing.core.model.MarketDataSnapshot;

import java.util.Objects;

/**
 * Single valuation job item inside a batch pricing request.
 */
public record BatchPricingItem(BondTermSheet termSheet, MarketDataSnapshot marketData) {
    public BatchPricingItem {
        Objects.requireNonNull(termSheet, "termSheet must not be null");
        Objects.requireNonNull(marketData, "marketData must not be null");
    }
}
