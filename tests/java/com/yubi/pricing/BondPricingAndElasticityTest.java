package com.yubi.pricing;

import com.yubi.pricing.core.batch.BatchPricingItem;
import com.yubi.pricing.core.batch.BatchPricingReport;
import com.yubi.pricing.core.batch.ConcurrentBatchPricingEngine;
import com.yubi.pricing.core.convention.CouponFrequency;
import com.yubi.pricing.core.convention.DayCountConvention;
import com.yubi.pricing.core.elasticity.ElasticityAnalysisResult;
import com.yubi.pricing.core.elasticity.ElasticityModel;
import com.yubi.pricing.core.elasticity.PriceElasticityEngine;
import com.yubi.pricing.core.engine.BondPricingEngine;
import com.yubi.pricing.core.model.BondTermSheet;
import com.yubi.pricing.core.model.MarketDataSnapshot;
import com.yubi.pricing.core.model.PricingResult;
import com.yubi.pricing.core.model.YieldCurve;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class BondPricingAndElasticityTest {

    private final BondPricingEngine engine = new BondPricingEngine();

    @Autowired
    private MockMvc mockMvc;

    @Test
    void parBulletBondOnCouponDateShouldPriceExactlyAtFaceValue() {
        LocalDate issue = LocalDate.of(2026, 6, 15);
        BondTermSheet parBond = BondTermSheet.builder("PAR-BULLET")
                .faceValue(1000)
                .issueDate(issue)
                .maturityDate(LocalDate.of(2031, 6, 15))
                .couponRate(0.08)
                .frequency(CouponFrequency.SEMI_ANNUAL)
                .dayCount(DayCountConvention.Thirty360Us.INSTANCE)
                .build();

        PricingResult result = engine.price(parBond, MarketDataSnapshot.fromYield(issue, 0.08));
        assertThat(result.accruedInterest().doubleValue()).isCloseTo(0.0, within(1e-6));
        assertThat(result.cleanPrice().doubleValue()).isCloseTo(1000.0, within(1e-4));
        assertThat(result.dirtyPrice().doubleValue()).isCloseTo(1000.0, within(1e-4));
    }

    @Test
    void exDividendWindowShouldProduceNegativeAccruedAndMaintainDirtyCleanParity() {
        BondTermSheet exDivBond = BondTermSheet.builder("EX-DIV-BOND")
                .faceValue(1000)
                .issueDate(LocalDate.of(2026, 1, 15))
                .maturityDate(LocalDate.of(2030, 1, 15))
                .couponRate(0.08)
                .frequency(CouponFrequency.SEMI_ANNUAL)
                .dayCount(DayCountConvention.Actual365Fixed.INSTANCE)
                .exDividendDays(10)
                .build();

        // Next coupon is 2026-07-15; 2026-07-10 is inside 10-day ex-div window
        LocalDate settlement = LocalDate.of(2026, 7, 10);
        PricingResult result = engine.price(exDivBond, MarketDataSnapshot.fromYield(settlement, 0.08));
        assertThat(result.accruedInterest().doubleValue()).isNegative();
        assertThat(result.cleanPrice().add(result.accruedInterest()).doubleValue())
                .isCloseTo(result.dirtyPrice().doubleValue(), within(1e-5));
    }

    @Test
    void dv01ShouldMatchFiniteDifferenceYieldShock() {
        BondTermSheet bond = BondTermSheet.builder("DV01-BOND")
                .faceValue(1000)
                .issueDate(LocalDate.of(2026, 6, 15))
                .maturityDate(LocalDate.of(2036, 6, 15))
                .couponRate(0.075)
                .frequency(CouponFrequency.SEMI_ANNUAL)
                .dayCount(DayCountConvention.Thirty360Us.INSTANCE)
                .build();

        LocalDate settle = LocalDate.of(2026, 9, 15);
        double y0 = 0.082;
        PricingResult base = engine.price(bond, MarketDataSnapshot.fromYield(settle, y0));
        PricingResult up = engine.price(bond, MarketDataSnapshot.fromYield(settle, y0 + 0.0001));
        PricingResult down = engine.price(bond, MarketDataSnapshot.fromYield(settle, y0 - 0.0001));

        double centralFdDv01 = (down.dirtyPrice().doubleValue() - up.dirtyPrice().doubleValue()) / 2.0;
        assertThat(base.dv01().doubleValue()).isCloseTo(centralFdDv01, within(1e-3));
    }

    @Test
    void curvePricingAndPriceElasticityClearingShouldBeConsistent() {
        LocalDate settle = LocalDate.of(2026, 6, 15);
        BondTermSheet bond = BondTermSheet.builder("CURVE-ELAST")
                .faceValue(1000)
                .issueDate(settle)
                .maturityDate(LocalDate.of(2031, 6, 15))
                .couponRate(0.085)
                .frequency(CouponFrequency.SEMI_ANNUAL)
                .dayCount(DayCountConvention.Thirty360Us.INSTANCE)
                .build();

        YieldCurve curve = new YieldCurve(List.of(
                new YieldCurve.CurvePoint(1.0, 0.070),
                new YieldCurve.CurvePoint(5.0, 0.078)
        ), false);

        MarketDataSnapshot md = MarketDataSnapshot.fromCurve(settle, curve, BigDecimal.valueOf(70));
        PricingResult curvePriced = engine.price(bond, md);
        assertThat(curvePriced.solverMethod()).startsWith("CURVE+");

        PriceElasticityEngine elasticityEngine = new PriceElasticityEngine(engine);
        ElasticityModel model = new ElasticityModel.ConstantElasticity(
                curvePriced.cleanPrice(), BigDecimal.valueOf(1000), BigDecimal.valueOf(-2.0));
        ElasticityAnalysisResult analysis = elasticityEngine.analyze(bond, md, model, BigDecimal.valueOf(1100));

        assertThat(analysis.pointPriceElasticity().doubleValue()).isCloseTo(-2.0, within(1e-4));
        assertThat(analysis.elasticityRegime()).isEqualTo("ELASTIC");
        assertThat(analysis.clearingCleanPrice().doubleValue()).isLessThan(curvePriced.cleanPrice().doubleValue());
        assertThat(analysis.clearingYield().doubleValue()).isGreaterThan(curvePriced.yieldToMaturity().doubleValue());
        assertThat(analysis.fillRatio().doubleValue()).isCloseTo(1.0, within(1e-4));
    }

    @Test
    void concurrentBatchEngineShouldMatchSingleThreadBitForBit() {
        ConcurrentBatchPricingEngine batchEngine = new ConcurrentBatchPricingEngine(engine);
        LocalDate settle = LocalDate.of(2026, 6, 15);
        BondTermSheet ts = BondTermSheet.builder("BATCH-BOND")
                .faceValue(1000)
                .issueDate(settle)
                .maturityDate(LocalDate.of(2030, 6, 15))
                .couponRate(0.08)
                .frequency(CouponFrequency.SEMI_ANNUAL)
                .dayCount(DayCountConvention.Actual365Fixed.INSTANCE)
                .build();

        List<BatchPricingItem> items = java.util.stream.IntStream.range(0, 200)
                .mapToObj(i -> new BatchPricingItem(ts, MarketDataSnapshot.fromYield(settle, 0.05 + i * 0.0005)))
                .toList();

        BatchPricingReport r1 = batchEngine.priceBatch(items, 1);
        BatchPricingReport r4 = batchEngine.priceBatch(items, 4);
        assertThat(r1.deterministicChecksum()).isEqualTo(r4.deterministicChecksum());
        assertThat(r4.results()).hasSize(200);
    }

    @Test
    void rolledCouponPaymentDateAndDistressedYieldInversionShouldHold() {
        // 2026-05-30 is Saturday; FOLLOWING rolls paymentDate to Monday 2026-06-01
        BondTermSheet rolledBond = BondTermSheet.builder("ROLLED-COUPON")
                .faceValue(1000)
                .issueDate(LocalDate.of(2025, 11, 30))
                .maturityDate(LocalDate.of(2028, 11, 30))
                .couponRate(0.08)
                .frequency(CouponFrequency.SEMI_ANNUAL)
                .dayCount(DayCountConvention.Actual365Fixed.INSTANCE)
                .businessDayConvention(com.yubi.pricing.core.convention.BusinessDayConvention.FOLLOWING)
                .build();

        // Settle on Sunday 2026-05-31 between unadjustedEnd (May 30) and paymentDate (June 1)
        PricingResult rolledResult = engine.price(
                rolledBond, MarketDataSnapshot.fromYield(LocalDate.of(2026, 5, 31), 0.08));
        assertThat(rolledResult.accruedInterest().doubleValue()).isPositive();
        assertThat(rolledResult.cleanPrice().add(rolledResult.accruedInterest()).doubleValue())
                .isCloseTo(rolledResult.dirtyPrice().doubleValue(), within(1e-5));

        // Distressed deep-discount clean price forcing wide solver search (implied YTM > 80%)
        PricingResult distressed = engine.price(
                rolledBond, MarketDataSnapshot.fromCleanPrice(LocalDate.of(2026, 1, 15), BigDecimal.valueOf(180.0)));
        assertThat(distressed.yieldToMaturity().doubleValue()).isGreaterThan(0.50);
        PricingResult roundTrip = engine.price(
                rolledBond, MarketDataSnapshot.fromYield(LocalDate.of(2026, 1, 15), distressed.yieldToMaturity().doubleValue()));
        assertThat(roundTrip.cleanPrice().doubleValue()).isCloseTo(180.0, within(1e-3));
    }

    @Test
    void fiveYearZeroCouponWithIcmaShouldPriceAccurately() {
        LocalDate issue = LocalDate.of(2026, 6, 15);
        BondTermSheet zeroIcma = BondTermSheet.builder("ZERO-5Y-ICMA")
                .faceValue(1000)
                .issueDate(issue)
                .maturityDate(LocalDate.of(2031, 6, 15))
                .couponRate(0.0)
                .frequency(CouponFrequency.ZERO)
                .dayCount(DayCountConvention.ActualActualIcma.INSTANCE)
                .build();

        PricingResult result = engine.price(zeroIcma, MarketDataSnapshot.fromYield(issue, 0.10));
        double expected = 1000.0 / Math.pow(1.10, 5.0); // 620.921323
        assertThat(result.dirtyPrice().doubleValue()).isCloseTo(expected, within(1e-4));
        assertThat(result.cleanPrice().doubleValue()).isCloseTo(expected, within(1e-4));
    }

    @Test
    void zeroCouponRateWithAnnualFrequencyShouldPriceAccuratelyMidPeriod() {
        BondTermSheet zeroAnnual = BondTermSheet.builder("ZERO-RATE-ANNUAL")
                .faceValue(1000)
                .issueDate(LocalDate.of(2026, 1, 1))
                .maturityDate(LocalDate.of(2031, 1, 1))
                .couponRate(0.0)
                .frequency(CouponFrequency.ANNUAL)
                .dayCount(DayCountConvention.ActualActualIcma.INSTANCE)
                .build();

        LocalDate settlement = LocalDate.of(2026, 7, 1);
        PricingResult result = engine.price(zeroAnnual, MarketDataSnapshot.fromYield(settlement, 0.10));
        // Remaining in 2026: 184 / 365 years + 4 full annual periods = 4.50410959 years
        double expected = 1000.0 / Math.pow(1.10, 4.0 + 184.0 / 365.0); // 650.9675
        assertThat(result.accruedInterest().doubleValue()).isCloseTo(0.0, within(1e-6));
        assertThat(result.dirtyPrice().doubleValue()).isCloseTo(expected, within(1e-3));
        assertThat(result.cleanPrice().doubleValue()).isCloseTo(expected, within(1e-3));
    }

    @Test
    void flatContinuousCompoundingYieldCurveShouldMatchExactExponentialDiscounting() {
        LocalDate issue = LocalDate.of(2026, 6, 15);
        BondTermSheet zero2Y = BondTermSheet.builder("ZERO-2Y-CONT")
                .faceValue(1000)
                .issueDate(issue)
                .maturityDate(LocalDate.of(2028, 6, 15))
                .couponRate(0.0)
                .frequency(CouponFrequency.ZERO)
                .dayCount(DayCountConvention.ActualActualIcma.INSTANCE)
                .build();

        YieldCurve flatCont = new YieldCurve(List.of(new YieldCurve.CurvePoint(1.0, 0.10)), true);
        PricingResult result = engine.price(zero2Y, MarketDataSnapshot.fromCurve(issue, flatCont, BigDecimal.ZERO));
        double expected = 1000.0 * Math.exp(-0.20); // 818.730753
        assertThat(result.dirtyPrice().doubleValue()).isCloseTo(expected, within(1e-4));
        assertThat(result.solverMethod()).startsWith("CURVE_CONT+");
    }

    @Test
    void longFirstAndLastIcmaStubAccruedShouldStayConsistentWithSchedule() {
        BondTermSheet longStubBond = BondTermSheet.builder("LONG-STUB-ICMA")
                .faceValue(1000)
                .issueDate(LocalDate.of(2026, 1, 15))
                .firstCouponDate(LocalDate.of(2026, 10, 15)) // 9-month long first stub
                .penultimateCouponDate(LocalDate.of(2027, 10, 15))
                .maturityDate(LocalDate.of(2028, 7, 15)) // 9-month long back stub
                .couponRate(0.08)
                .frequency(CouponFrequency.SEMI_ANNUAL)
                .dayCount(DayCountConvention.ActualActualIcma.INSTANCE)
                .build();

        // Settle right at the end of the long first stub's first notional sub-period
        PricingResult midFirstStub = engine.price(
                longStubBond, MarketDataSnapshot.fromYield(LocalDate.of(2026, 4, 15), 0.08));
        assertThat(midFirstStub.accruedInterest().doubleValue()).isGreaterThan(0.0);
        assertThat(midFirstStub.accruedInterest())
                .isLessThan(midFirstStub.schedule().getFirst().couponAmount());

        // Settle inside long back stub
        PricingResult midLastStub = engine.price(
                longStubBond, MarketDataSnapshot.fromYield(LocalDate.of(2028, 4, 15), 0.08));
        assertThat(midLastStub.accruedInterest().doubleValue()).isGreaterThan(39.0);
        assertThat(midLastStub.cleanPrice().add(midLastStub.accruedInterest()).doubleValue())
                .isCloseTo(midLastStub.dirtyPrice().doubleValue(), within(1e-5));
    }

    @Test
    void extremeYieldsLargeFaceValueAndOffCycleAmortSettlementShouldHold() {
        LocalDate issue = LocalDate.of(2026, 1, 1);
        BondTermSheet largeBond = BondTermSheet.builder("LARGE-NOTIONAL")
                .faceValue(BigDecimal.valueOf(1_000_000_000L))
                .issueDate(issue)
                .maturityDate(LocalDate.of(2031, 1, 1))
                .couponRate(0.075)
                .frequency(CouponFrequency.SEMI_ANNUAL)
                .dayCount(DayCountConvention.Thirty360Us.INSTANCE)
                .build();

        PricingResult negYield = engine.price(largeBond, MarketDataSnapshot.fromYield(issue, -0.05));
        PricingResult highYield = engine.price(largeBond, MarketDataSnapshot.fromYield(issue, 0.65));
        assertThat(negYield.dirtyPrice()).isGreaterThan(largeBond.faceValue());
        assertThat(highYield.dirtyPrice()).isLessThan(largeBond.faceValue());

        PricingResult invertedHigh = engine.price(
                largeBond, MarketDataSnapshot.fromCleanPrice(issue, highYield.cleanPrice()));
        assertThat(invertedHigh.yieldToMaturity().doubleValue()).isCloseTo(0.65, within(1e-6));

        // Off-cycle amortization settlement check
        BondTermSheet offCycle = BondTermSheet.builder("OFF-CYCLE-SETTLE")
                .faceValue(1000)
                .issueDate(LocalDate.of(2026, 1, 1))
                .maturityDate(LocalDate.of(2027, 1, 1))
                .couponRate(0.08)
                .frequency(CouponFrequency.ANNUAL)
                .dayCount(DayCountConvention.Actual365Fixed.INSTANCE)
                .businessDayConvention(com.yubi.pricing.core.convention.BusinessDayConvention.UNADJUSTED)
                .amortizationSchedule(List.of(
                        new com.yubi.pricing.core.model.AmortizationStep(LocalDate.of(2026, 7, 1), BigDecimal.valueOf(500))))
                .build();
        PricingResult postAmort = engine.price(offCycle, MarketDataSnapshot.fromYield(LocalDate.of(2026, 10, 1), 0.08));
        // 181 days on 1000 + 92 days on 500
        double expectedAccrued = 1000.0 * 0.08 * (181.0 / 365.0) + 500.0 * 0.08 * (92.0 / 365.0);
        assertThat(postAmort.accruedInterest().doubleValue()).isCloseTo(expectedAccrued, within(1e-4));
    }

    @Test
    void invalidInputsUnreachableIssuanceAndExcessiveThreadsShouldBeRejectedOrFlagged() throws Exception {
        LocalDate settle = LocalDate.of(2026, 6, 15);
        BondTermSheet bond = BondTermSheet.builder("GUARD-BOND")
                .faceValue(1000)
                .issueDate(settle)
                .maturityDate(LocalDate.of(2030, 6, 15))
                .couponRate(0.08)
                .frequency(CouponFrequency.SEMI_ANNUAL)
                .dayCount(DayCountConvention.Thirty360Us.INSTANCE)
                .build();

        // Conflicting market inputs
        assertThatThrownBy(() -> new MarketDataSnapshot(
                settle, YieldCurve.flat(0.08), BigDecimal.ZERO, BigDecimal.valueOf(1000), null))
                .isInstanceOf(IllegalArgumentException.class);

        // Duplicate curve tenors
        assertThatThrownBy(() -> new YieldCurve(List.of(
                new YieldCurve.CurvePoint(1.0, 0.06),
                new YieldCurve.CurvePoint(1.0, 0.07)
        ), false)).isInstanceOf(IllegalArgumentException.class);

        // Unbracketable target price (cannot converge)
        assertThatThrownBy(() -> engine.price(
                bond, MarketDataSnapshot.fromCleanPrice(settle, BigDecimal.valueOf(5_000_000))))
                .isInstanceOf(IllegalArgumentException.class);

        // Unreachable issuance quantity in LinearDemand
        PriceElasticityEngine elasEngine = new PriceElasticityEngine(engine);
        ElasticityAnalysisResult unreachable = elasEngine.analyze(
                bond,
                MarketDataSnapshot.fromYield(settle, 0.08),
                new ElasticityModel.LinearDemand(BigDecimal.valueOf(1200), BigDecimal.valueOf(-0.5)),
                BigDecimal.valueOf(2000));
        assertThat(unreachable.clearingAchieved()).isFalse();
        assertThat(unreachable.clearingStatus()).isEqualTo("UNREACHABLE_ISSUANCE_QUANTITY");
        assertThat(unreachable.clearingCleanPrice()).isNull();

        // Excessive batch threads capped safely & non-positive rejected
        ConcurrentBatchPricingEngine batchEngine = new ConcurrentBatchPricingEngine(engine);
        assertThatThrownBy(() -> batchEngine.priceBatch(List.of(), 0))
                .isInstanceOf(IllegalArgumentException.class);
        List<BatchPricingItem> items = java.util.stream.IntStream.range(0, 100)
                .mapToObj(i -> new BatchPricingItem(bond, MarketDataSnapshot.fromYield(settle, 0.08)))
                .toList();
        BatchPricingReport capped = batchEngine.priceBatch(items, 10_000);
        assertThat(capped.threadsUsed()).isLessThanOrEqualTo(ConcurrentBatchPricingEngine.MAX_WORKER_THREADS);

        // Missing elasticity parameters via REST API should return 400 (not 500 NPE)
        String incompleteElasticity = """
                {
                  "termSheet": {
                    "instrumentId": "API-ELAST-BAD",
                    "faceValue": 1000,
                    "issueDate": "2026-06-15",
                    "maturityDate": "2031-06-15",
                    "couponRate": 0.085,
                    "frequency": "SEMI_ANNUAL",
                    "dayCount": "30/360_US"
                  },
                  "marketData": {
                    "settlementDate": "2026-06-15",
                    "flatYield": 0.085
                  },
                  "modelType": "CONSTANT_ELASTICITY",
                  "targetIssuanceQuantity": 1100
                }
                """;
        mockMvc.perform(post("/api/v1/bonds/elasticity")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(incompleteElasticity))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_FINANCIAL_INPUT"));
    }

    @Test
    void restApiEndpointsShouldReturnValidPricingAndRejectBadRequests() throws Exception {
        mockMvc.perform(get("/api/v1/samples"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.archetypeCount").value(5));

        String pricePayload = """
                {
                  "termSheet": {
                    "instrumentId": "API-BOND-01",
                    "faceValue": 1000,
                    "issueDate": "2026-06-15",
                    "maturityDate": "2031-06-15",
                    "couponRate": 0.085,
                    "frequency": "SEMI_ANNUAL",
                    "dayCount": "30/360_US"
                  },
                  "marketData": {
                    "settlementDate": "2026-06-15",
                    "flatYield": 0.085
                  }
                }
                """;
        mockMvc.perform(post("/api/v1/bonds/price")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(pricePayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cleanPrice").value(1000.0));

        String invalidPayload = """
                {
                  "termSheet": {
                    "instrumentId": "BAD-BOND",
                    "faceValue": -100,
                    "issueDate": "2026-06-15",
                    "maturityDate": "2025-06-15",
                    "couponRate": 0.08,
                    "frequency": "SEMI_ANNUAL",
                    "dayCount": "30/360_US"
                  },
                  "marketData": {
                    "settlementDate": "2026-06-15",
                    "flatYield": 0.08
                  }
                }
                """;
        mockMvc.perform(post("/api/v1/bonds/price")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidPayload))
                .andExpect(status().isBadRequest());
    }
}
