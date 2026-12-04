package com.yubi.pricing.core.batch;

import com.yubi.pricing.core.model.PricingResult;

import java.util.List;

/**
 * Deterministic batch valuation output with per-bond latency percentiles and integrity checksum.
 */
public record BatchPricingReport(
        List<PricingResult> results,
        int totalBonds,
        int threadsUsed,
        long totalDurationMicros,
        double throughputBondsPerSec,
        double p50LatencyMicros,
        double p95LatencyMicros,
        double p99LatencyMicros,
        String deterministicChecksum
) {
}
