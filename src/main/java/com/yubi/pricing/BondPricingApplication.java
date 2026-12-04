package com.yubi.pricing;

import com.yubi.pricing.cli.EvaluationRunner;
import com.yubi.pricing.core.batch.ConcurrentBatchPricingEngine;
import com.yubi.pricing.core.elasticity.PriceElasticityEngine;
import com.yubi.pricing.core.engine.BondPricingEngine;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.util.Arrays;

/**
 * Application entrypoint supporting both one-command CLI evaluation/benchmarking
 * ({@code --mode=eval}) and Spring Boot REST API server mode ({@code --mode=server}).
 */
@SpringBootApplication
public class BondPricingApplication {

    public static void main(String[] args) {
        boolean evalMode = Arrays.stream(args).anyMatch(a -> "--mode=eval".equalsIgnoreCase(a));
        if (evalMode) {
            EvaluationRunner.runAll();
            return;
        }
        SpringApplication.run(BondPricingApplication.class, args);
    }

    @Bean
    public BondPricingEngine bondPricingEngine() {
        return new BondPricingEngine();
    }

    @Bean
    public ConcurrentBatchPricingEngine concurrentBatchPricingEngine(BondPricingEngine engine) {
        return new ConcurrentBatchPricingEngine(engine);
    }

    @Bean
    public PriceElasticityEngine priceElasticityEngine(BondPricingEngine engine) {
        return new PriceElasticityEngine(engine);
    }
}
