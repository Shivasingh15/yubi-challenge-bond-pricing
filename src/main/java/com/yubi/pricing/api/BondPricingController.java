package com.yubi.pricing.api;

import com.yubi.pricing.cli.SampleBondCatalog;
import com.yubi.pricing.core.batch.BatchPricingItem;
import com.yubi.pricing.core.batch.BatchPricingReport;
import com.yubi.pricing.core.batch.ConcurrentBatchPricingEngine;
import com.yubi.pricing.core.elasticity.ElasticityAnalysisResult;
import com.yubi.pricing.core.elasticity.PriceElasticityEngine;
import com.yubi.pricing.core.engine.BondPricingEngine;
import com.yubi.pricing.core.model.PricingResult;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * REST endpoints exposing deterministic single-bond pricing, concurrent batch valuation,
 * and institutional demand elasticity clearing analysis.
 */
@RestController
@RequestMapping("/api/v1")
public class BondPricingController {

    private final BondPricingEngine pricingEngine;
    private final ConcurrentBatchPricingEngine batchEngine;
    private final PriceElasticityEngine elasticityEngine;

    public BondPricingController(
            BondPricingEngine pricingEngine,
            ConcurrentBatchPricingEngine batchEngine,
            PriceElasticityEngine elasticityEngine
    ) {
        this.pricingEngine = pricingEngine;
        this.batchEngine = batchEngine;
        this.elasticityEngine = elasticityEngine;
    }

    @PostMapping("/bonds/price")
    public PricingResult priceSingle(@Valid @RequestBody BondPricingDto.SinglePriceRequest request) {
        return pricingEngine.price(request.termSheet().toDomain(), request.marketData().toDomain());
    }

    @PostMapping("/bonds/batch")
    public BatchPricingReport priceBatch(@Valid @RequestBody BondPricingDto.BatchPriceRequest request) {
        List<BatchPricingItem> items = request.items().stream()
                .map(BondPricingDto.SinglePriceRequest::toBatchItem)
                .toList();
        int threads = request.threads() != null
                ? request.threads()
                : Math.max(2, Runtime.getRuntime().availableProcessors());
        return batchEngine.priceBatch(items, threads);
    }

    @PostMapping("/bonds/elasticity")
    public ElasticityAnalysisResult analyzeElasticity(@Valid @RequestBody BondPricingDto.ElasticityRequest request) {
        return elasticityEngine.analyze(
                request.termSheet().toDomain(),
                request.marketData().toDomain(),
                request.toModel(),
                request.targetIssuanceQuantity()
        );
    }

    @GetMapping("/samples")
    public Map<String, Object> getSamples() {
        List<BatchPricingItem> archetypes = SampleBondCatalog.coreArchetypes();
        List<PricingResult> results = archetypes.stream()
                .map(item -> pricingEngine.price(item.termSheet(), item.marketData()))
                .toList();
        List<Map<String, Object>> presets = archetypes.stream()
                .map(item -> {
                    var ts = item.termSheet();
                    var md = item.marketData();
                    double ytm = pricingEngine.price(ts, md).yieldToMaturity().doubleValue();
                    return Map.<String, Object>of(
                            "instrumentId", ts.instrumentId(),
                            "faceValue", ts.faceValue(),
                            "issueDate", ts.issueDate().toString(),
                            "maturityDate", ts.maturityDate().toString(),
                            "settlementDate", md.settlementDate().toString(),
                            "couponRatePct", ts.couponRate().doubleValue() * 100.0,
                            "frequency", ts.frequency().name(),
                            "dayCount", ts.dayCount().code(),
                            "yieldPct", Math.round(ytm * 10_000_000.0) / 100_000.0
                    );
                })
                .toList();
        return Map.of(
                "archetypeCount", results.size(),
                "presets", presets,
                "results", results
        );
    }
}
