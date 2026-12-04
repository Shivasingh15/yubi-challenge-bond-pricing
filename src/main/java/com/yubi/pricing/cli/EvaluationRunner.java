package com.yubi.pricing.cli;

import com.yubi.pricing.core.batch.BatchPricingItem;
import com.yubi.pricing.core.batch.BatchPricingReport;
import com.yubi.pricing.core.batch.ConcurrentBatchPricingEngine;
import com.yubi.pricing.core.elasticity.DemandSensitivityPoint;
import com.yubi.pricing.core.elasticity.ElasticityAnalysisResult;
import com.yubi.pricing.core.elasticity.ElasticityModel;
import com.yubi.pricing.core.elasticity.PriceElasticityEngine;
import com.yubi.pricing.core.engine.BondPricingEngine;
import com.yubi.pricing.core.model.CashFlow;
import com.yubi.pricing.core.model.MarketDataSnapshot;
import com.yubi.pricing.core.model.PricingResult;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;

/**
 * End-to-end deterministic CLI evaluation and benchmarking harness.
 * Designed as the one-command verification routine completing well inside 3 minutes.
 */
public final class EvaluationRunner {

    private static final int WARMUP_BONDS = 2_000;
    private static final int BENCHMARK_BONDS = 20_000;

    private EvaluationRunner() {
    }

    public static void runAll() {
        long suiteStart = System.nanoTime();
        BondPricingEngine engine = new BondPricingEngine();
        ConcurrentBatchPricingEngine batchEngine = new ConcurrentBatchPricingEngine(engine);
        PriceElasticityEngine elasticityEngine = new PriceElasticityEngine(engine);

        System.out.println("================================================================================");
        System.out.println(" YUBI HIGH-PRECISION BOND PRICING ENGINE :: END-TO-END VERIFICATION & BENCHMARK");
        System.out.println("================================================================================");

        // 1. Archetype Valuation & Runtime Invariant Check
        List<BatchPricingItem> archetypes = SampleBondCatalog.coreArchetypes();
        System.out.println("\n[1/4] Complex Term-Sheet Valuation & Runtime Invariant Checks");
        System.out.printf("%-26s | %11s | %11s | %10s | %9s | %8s | %8s | %s%n",
                "Instrument", "DirtyPrice", "CleanPrice", "Accrued", "YTM (%)", "ModDur", "DV01", "Solver");
        System.out.println("-".repeat(106));

        for (BatchPricingItem item : archetypes) {
            PricingResult r = engine.price(item.termSheet(), item.marketData());
            verifyPricingInvariants(item, r);
            System.out.printf(Locale.US,
                    "%-26s | %11.4f | %11.4f | %10.4f | %9.4f | %8.4f | %8.4f | %s (%d)%n",
                    r.instrumentId(),
                    r.dirtyPrice(),
                    r.cleanPrice(),
                    r.accruedInterest(),
                    r.yieldToMaturity().multiply(BigDecimal.valueOf(100)),
                    r.modifiedDuration(),
                    r.dv01(),
                    r.solverMethod(),
                    r.solverIterations());
        }
        System.out.println("-> All archetype invariants verified: PASS (clean/dirty parity, principal conservation, round-trip YTM)");

        // 2. Price Elasticity of Demand Analysis
        System.out.println("\n[2/4] Price Elasticity of Demand & Market-Clearing Analysis");
        BatchPricingItem primaryBond = archetypes.getFirst();
        ElasticityModel isoElastic = new ElasticityModel.ConstantElasticity(
                BigDecimal.valueOf(1000.0), BigDecimal.valueOf(1500.0), BigDecimal.valueOf(-2.40));
        ElasticityAnalysisResult isoRes = elasticityEngine.analyze(
                primaryBond.termSheet(), primaryBond.marketData(), isoElastic, BigDecimal.valueOf(1650.0));
        printElasticitySummary("Iso-Elastic Institutional Curve (E_d = -2.40)", isoRes);

        ElasticityModel orderBook = SampleBondCatalog.sampleOrderBookElasticity();
        ElasticityAnalysisResult bookRes = elasticityEngine.analyze(
                primaryBond.termSheet(), primaryBond.marketData(), orderBook, BigDecimal.valueOf(1250.0));
        printElasticitySummary("Institutional Order-Book Demand Schedule", bookRes);

        // 3. JVM Warmup & High-Throughput Concurrency Parity Benchmark
        System.out.println("\n[3/4] High-Throughput Batch Benchmark & Concurrency Determinism Proof");
        List<BatchPricingItem> warmupBatch = SampleBondCatalog.generateSyntheticPortfolio(WARMUP_BONDS);
        batchEngine.priceBatch(warmupBatch, Runtime.getRuntime().availableProcessors());

        List<BatchPricingItem> benchmarkBatch = SampleBondCatalog.generateSyntheticPortfolio(BENCHMARK_BONDS);
        BatchPricingReport singleThread = batchEngine.priceBatch(benchmarkBatch, 1);
        int workerThreads = Math.max(2, Runtime.getRuntime().availableProcessors());
        BatchPricingReport multiThread = batchEngine.priceBatch(benchmarkBatch, workerThreads);

        if (!singleThread.deterministicChecksum().equals(multiThread.deterministicChecksum())) {
            throw new IllegalStateException("Concurrency parity violation! Single="
                    + singleThread.deterministicChecksum() + ", Multi=" + multiThread.deterministicChecksum());
        }

        double speedup = (double) singleThread.totalDurationMicros() / Math.max(1L, multiThread.totalDurationMicros());
        System.out.printf(Locale.US,
                "Single-Thread (%d bonds): %.2f ms | %.0f bonds/sec | p50=%.2f us | p95=%.2f us | p99=%.2f us | sha256=%s%n",
                singleThread.totalBonds(),
                singleThread.totalDurationMicros() / 1_000.0,
                singleThread.throughputBondsPerSec(),
                singleThread.p50LatencyMicros(),
                singleThread.p95LatencyMicros(),
                singleThread.p99LatencyMicros(),
                singleThread.deterministicChecksum());
        System.out.printf(Locale.US,
                "Multi-Thread  (%dT, %d): %.2f ms | %.0f bonds/sec | p50=%.2f us | p95=%.2f us | p99=%.2f us | sha256=%s | Speedup=%.2fx%n",
                multiThread.threadsUsed(),
                multiThread.totalBonds(),
                multiThread.totalDurationMicros() / 1_000.0,
                multiThread.throughputBondsPerSec(),
                multiThread.p50LatencyMicros(),
                multiThread.p95LatencyMicros(),
                multiThread.p99LatencyMicros(),
                multiThread.deterministicChecksum(),
                speedup);
        System.out.println("-> Single-thread vs Multi-thread bit-for-bit parity: VERIFIED");

        // 4. Execution Summary
        long elapsedMs = (System.nanoTime() - suiteStart) / 1_000_000L;
        System.out.println("\n[4/4] Summary");
        System.out.printf(Locale.US, "Completed end-to-end verification & benchmark in %d ms (limit: 180000 ms). STATUS: OK%n", elapsedMs);
    }

    private static void verifyPricingInvariants(BatchPricingItem item, PricingResult result) {
        BigDecimal reconstructedDirty = result.cleanPrice().add(result.accruedInterest());
        if (reconstructedDirty.subtract(result.dirtyPrice()).abs().compareTo(new BigDecimal("0.000002")) > 0) {
            throw new IllegalStateException("Clean/Dirty parity broken for " + result.instrumentId());
        }

        BigDecimal principalSum = result.schedule().stream()
                .map(CashFlow::principalAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (principalSum.subtract(item.termSheet().faceValue()).abs().compareTo(new BigDecimal("0.0001")) > 0) {
            throw new IllegalStateException("Principal conservation broken for " + result.instrumentId());
        }

        // Round-trip verification against solved YTM
        BondPricingEngine verifier = new BondPricingEngine();
        PricingResult repriced = verifier.price(
                item.termSheet(),
                MarketDataSnapshot.fromYield(item.marketData().settlementDate(), result.yieldToMaturity().doubleValue()));
        if (repriced.dirtyPrice().subtract(result.dirtyPrice()).abs().compareTo(new BigDecimal("0.001")) > 0) {
            throw new IllegalStateException("Round-trip YTM parity broken for " + result.instrumentId());
        }
    }

    private static void printElasticitySummary(String label, ElasticityAnalysisResult res) {
        System.out.printf(Locale.US,
                "  * %s%n    Point E_d=%.4f (%s), Arc E_d=%.4f, Status=%s, Clearing Price=%.4f @ Clearing YTM=%.4f%%, FillRatio=%.2f%%, MarginalCost=%+.2f bps%n",
                label,
                res.pointPriceElasticity(),
                res.elasticityRegime(),
                res.arcPriceElasticity(),
                res.clearingStatus(),
                res.clearingCleanPrice(),
                res.clearingYield() != null ? res.clearingYield().multiply(BigDecimal.valueOf(100)) : null,
                res.fillRatio().multiply(BigDecimal.valueOf(100)),
                res.marginalFundingCostBps());
        for (DemandSensitivityPoint pt : res.sensitivityGrid()) {
            if (pt.yieldShockBps() == -50 || pt.yieldShockBps() == 0 || pt.yieldShockBps() == 50) {
                System.out.printf(Locale.US,
                        "      Shock %+4d bps -> YTM=%6.3f%% | Clean=%9.4f | Demand=%9.2f | Proceeds=%12.2f%n",
                        pt.yieldShockBps(),
                        pt.yieldToMaturity().multiply(BigDecimal.valueOf(100)),
                        pt.cleanPrice(),
                        pt.quantityDemanded(),
                        pt.grossProceeds());
            }
        }
    }
}
