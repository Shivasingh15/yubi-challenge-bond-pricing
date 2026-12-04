package com.yubi.pricing;

import com.yubi.pricing.core.batch.BatchPricingItem;
import com.yubi.pricing.core.batch.BatchPricingReport;
import com.yubi.pricing.core.batch.ConcurrentBatchPricingEngine;
import com.yubi.pricing.core.convention.CouponFrequency;
import com.yubi.pricing.core.convention.DayCountConvention;
import com.yubi.pricing.core.engine.BondPricingEngine;
import com.yubi.pricing.core.model.BondTermSheet;
import com.yubi.pricing.core.model.CashFlow;
import com.yubi.pricing.core.model.MarketDataSnapshot;
import com.yubi.pricing.core.model.PricingResult;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.DoubleRange;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.Scale;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * Property-based invariant proofs across randomized fixed-income term sheets and yield shocks.
 */
class BondPricingInvariantProperties {

    private final BondPricingEngine engine = new BondPricingEngine();
    private final ConcurrentBatchPricingEngine batchEngine = new ConcurrentBatchPricingEngine(engine);

    @Property(tries = 120)
    void cleanPlusAccruedAlwaysEqualsDirtyPrice(
            @ForAll @IntRange(min = 1, max = 15) int maturityYears,
            @ForAll @IntRange(min = 0, max = 400) int settleOffsetDays,
            @ForAll @DoubleRange(min = 0.0, max = 0.16) double couponRate,
            @ForAll @DoubleRange(min = -0.02, max = 0.30) double yieldRate,
            @ForAll("frequencies") CouponFrequency frequency,
            @ForAll("dayCounts") DayCountConvention dayCount
    ) {
        BondTermSheet ts = buildBond("PROP-PARITY", maturityYears, couponRate, frequency, dayCount);
        LocalDate settle = ts.issueDate().plusDays(Math.min(settleOffsetDays, maturityYears * 365 - 10));
        PricingResult r = engine.price(ts, MarketDataSnapshot.fromYield(settle, yieldRate));

        assertThat(r.cleanPrice().add(r.accruedInterest()).doubleValue())
                .isCloseTo(r.dirtyPrice().doubleValue(), within(2e-6));
    }

    @Property(tries = 120)
    void priceIsStrictlyMonotonicallyDecreasingInYield(
            @ForAll @IntRange(min = 1, max = 12) int maturityYears,
            @ForAll @DoubleRange(min = 0.0, max = 0.14) double couponRate,
            @ForAll @DoubleRange(min = 0.01, max = 0.25) double y1,
            @ForAll @Scale(4) @DoubleRange(min = 0.0005, max = 0.08) double deltaY,
            @ForAll("frequencies") CouponFrequency frequency
    ) {
        BondTermSheet ts = buildBond("PROP-MONO", maturityYears, couponRate, frequency, DayCountConvention.Actual365Fixed.INSTANCE);
        LocalDate settle = ts.issueDate().plusDays(45);

        PricingResult p1 = engine.price(ts, MarketDataSnapshot.fromYield(settle, y1));
        PricingResult p2 = engine.price(ts, MarketDataSnapshot.fromYield(settle, y1 + deltaY));

        assertThat(p2.dirtyPrice()).isLessThan(p1.dirtyPrice());
        assertThat(p2.cleanPrice()).isLessThan(p1.cleanPrice());
    }

    @Property(tries = 100)
    void ytmInversionRoundTripReproducesOriginalPrice(
            @ForAll @IntRange(min = 1, max = 10) int maturityYears,
            @ForAll @DoubleRange(min = 0.01, max = 0.14) double couponRate,
            @ForAll @DoubleRange(min = -0.01, max = 0.35) double trueYield,
            @ForAll("frequencies") CouponFrequency frequency
    ) {
        BondTermSheet ts = buildBond("PROP-RT", maturityYears, couponRate, frequency, DayCountConvention.Thirty360Us.INSTANCE);
        LocalDate settle = ts.issueDate().plusDays(30);

        PricingResult forward = engine.price(ts, MarketDataSnapshot.fromYield(settle, trueYield));
        PricingResult inverted = engine.price(ts, MarketDataSnapshot.fromCleanPrice(settle, forward.cleanPrice()));

        assertThat(inverted.yieldToMaturity().doubleValue()).isCloseTo(trueYield, within(1e-4));
        assertThat(inverted.dirtyPrice().doubleValue()).isCloseTo(forward.dirtyPrice().doubleValue(), within(1e-3));
    }

    @Property(tries = 80)
    void principalConservationAndConcurrencyParityAlwaysHold(
            @ForAll @IntRange(min = 2, max = 10) int maturityYears,
            @ForAll @DoubleRange(min = 0.02, max = 0.12) double couponRate,
            @ForAll("dayCounts") DayCountConvention dayCount
    ) {
        BondTermSheet ts = buildBond("PROP-CONSERVE", maturityYears, couponRate, CouponFrequency.SEMI_ANNUAL, dayCount);
        LocalDate settle = ts.issueDate().plusDays(20);
        List<BatchPricingItem> batch = java.util.stream.IntStream.range(0, 80)
                .mapToObj(i -> new BatchPricingItem(ts, MarketDataSnapshot.fromYield(settle, 0.04 + i * 0.001)))
                .toList();

        BatchPricingReport single = batchEngine.priceBatch(batch, 1);
        BatchPricingReport parallel = batchEngine.priceBatch(batch, 6);

        assertThat(single.deterministicChecksum()).isEqualTo(parallel.deterministicChecksum());
        assertThat(parallel.results()).isEqualTo(single.results());

        BigDecimal principalSum = single.results().getFirst().schedule().stream()
                .map(CashFlow::principalAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(principalSum).isEqualByComparingTo(ts.faceValue());
    }

    @Provide
    Arbitrary<CouponFrequency> frequencies() {
        return Arbitraries.of(
                CouponFrequency.ZERO,
                CouponFrequency.ANNUAL,
                CouponFrequency.SEMI_ANNUAL,
                CouponFrequency.QUARTERLY
        );
    }

    @Provide
    Arbitrary<DayCountConvention> dayCounts() {
        return Arbitraries.of(
                DayCountConvention.Actual360.INSTANCE,
                DayCountConvention.Actual365Fixed.INSTANCE,
                DayCountConvention.ActualActualIsda.INSTANCE,
                DayCountConvention.ActualActualIcma.INSTANCE,
                DayCountConvention.Thirty360Us.INSTANCE,
                DayCountConvention.ThirtyE360.INSTANCE
        );
    }

    private BondTermSheet buildBond(
            String id,
            int years,
            double coupon,
            CouponFrequency freq,
            DayCountConvention dc
    ) {
        LocalDate issue = LocalDate.of(2026, 1, 15);
        return BondTermSheet.builder(id)
                .faceValue(1000)
                .issueDate(issue)
                .maturityDate(issue.plusYears(years))
                .couponRate(freq == CouponFrequency.ZERO ? 0.0 : coupon)
                .frequency(freq)
                .dayCount(dc)
                .build();
    }
}
