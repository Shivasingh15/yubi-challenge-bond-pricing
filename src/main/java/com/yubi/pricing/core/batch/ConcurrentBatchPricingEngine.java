package com.yubi.pricing.core.batch;

import com.yubi.pricing.core.engine.BondPricingEngine;
import com.yubi.pricing.core.model.PricingResult;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Lock-free, chunk-partitioned concurrent batch bond pricing engine.
 * <p>
 * Each worker processes a disjoint slice {@code [start, end)} and writes directly
 * to pre-allocated output arrays, preserving deterministic input ordering without
 * synchronization overhead or cross-thread contention.
 */
public final class ConcurrentBatchPricingEngine {

    public static final int MAX_BATCH_SIZE = 1_000_000;
    public static final int MAX_WORKER_THREADS = 64;

    private final BondPricingEngine pricingEngine;

    public ConcurrentBatchPricingEngine(BondPricingEngine pricingEngine) {
        this.pricingEngine = Objects.requireNonNull(pricingEngine, "pricingEngine must not be null");
    }

    public BatchPricingReport priceBatch(List<BatchPricingItem> items, int requestedThreads) {
        Objects.requireNonNull(items, "items must not be null");
        if (requestedThreads <= 0) {
            throw new IllegalArgumentException("requestedThreads must be positive: " + requestedThreads);
        }
        if (items.size() > MAX_BATCH_SIZE) {
            throw new IllegalArgumentException("Batch size " + items.size() + " exceeds safe limit " + MAX_BATCH_SIZE);
        }
        if (items.isEmpty()) {
            return new BatchPricingReport(List.of(), 0, 1, 0L, 0.0, 0.0, 0.0, 0.0, "empty");
        }

        int n = items.size();
        int safeThreadCap = Math.min(MAX_WORKER_THREADS, Math.max(2, Runtime.getRuntime().availableProcessors() * 2));
        int threads = Math.max(1, Math.min(Math.min(requestedThreads, safeThreadCap), n));
        PricingResult[] results = new PricingResult[n];
        long[] latenciesNanos = new long[n];

        long batchStartNanos = System.nanoTime();
        if (threads == 1 || n < 64) {
            processSlice(items, 0, n, results, latenciesNanos);
            threads = 1;
        } else {
            executeParallelSlices(items, threads, results, latenciesNanos);
        }
        long batchDurationNanos = Math.max(1L, System.nanoTime() - batchStartNanos);

        List<PricingResult> resultList = List.of(results);
        Arrays.sort(latenciesNanos);
        double p50 = percentileMicros(latenciesNanos, 0.50);
        double p95 = percentileMicros(latenciesNanos, 0.95);
        double p99 = percentileMicros(latenciesNanos, 0.99);
        double throughput = (n * 1_000_000_000.0) / batchDurationNanos;
        String checksum = computeChecksum(resultList);

        return new BatchPricingReport(
                resultList,
                n,
                threads,
                batchDurationNanos / 1_000L,
                throughput,
                p50,
                p95,
                p99,
                checksum
        );
    }

    private void executeParallelSlices(
            List<BatchPricingItem> items,
            int threads,
            PricingResult[] results,
            long[] latenciesNanos
    ) {
        int n = items.size();
        int chunkSize = (n + threads - 1) / threads;
        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            List<Callable<Void>> tasks = new ArrayList<>(threads);
            for (int start = 0; start < n; start += chunkSize) {
                int s = start;
                int e = Math.min(n, start + chunkSize);
                tasks.add(() -> {
                    processSlice(items, s, e, results, latenciesNanos);
                    return null;
                });
            }
            List<Future<Void>> futures = executor.invokeAll(tasks);
            for (Future<Void> future : futures) {
                future.get();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Batch pricing interrupted", ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException runtimeEx) {
                throw runtimeEx;
            }
            throw new IllegalStateException("Batch pricing execution failed", cause);
        }
    }

    private void processSlice(
            List<BatchPricingItem> items,
            int start,
            int end,
            PricingResult[] results,
            long[] latenciesNanos
    ) {
        for (int i = start; i < end; i++) {
            BatchPricingItem item = items.get(i);
            long t0 = System.nanoTime();
            results[i] = pricingEngine.price(item.termSheet(), item.marketData());
            latenciesNanos[i] = System.nanoTime() - t0;
        }
    }

    private static double percentileMicros(long[] sortedNanos, double quantile) {
        if (sortedNanos.length == 0) {
            return 0.0;
        }
        int idx = Math.min(sortedNanos.length - 1, (int) Math.ceil(quantile * sortedNanos.length) - 1);
        idx = Math.max(0, idx);
        return sortedNanos[idx] / 1_000.0;
    }

    private static String computeChecksum(List<PricingResult> results) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (PricingResult r : results) {
                String line = r.instrumentId() + "|" + r.dirtyPrice() + "|" + r.cleanPrice()
                        + "|" + r.accruedInterest() + "|" + r.yieldToMaturity()
                        + "|" + r.macaulayDuration() + "|" + r.modifiedDuration()
                        + "|" + r.convexity() + "|" + r.dv01()
                        + "|" + r.schedule().size() + "\n";
                md.update(line.getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(md.digest()).substring(0, 16);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
