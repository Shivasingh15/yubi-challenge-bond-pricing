package com.yubi.pricing.cli;

import com.yubi.pricing.core.batch.BatchPricingItem;
import com.yubi.pricing.core.convention.BusinessDayConvention;
import com.yubi.pricing.core.convention.CouponFrequency;
import com.yubi.pricing.core.convention.DayCountConvention;
import com.yubi.pricing.core.convention.HolidayCalendar;
import com.yubi.pricing.core.elasticity.ElasticityModel;
import com.yubi.pricing.core.model.AmortizationStep;
import com.yubi.pricing.core.model.BondTermSheet;
import com.yubi.pricing.core.model.CouponStep;
import com.yubi.pricing.core.model.MarketDataSnapshot;
import com.yubi.pricing.core.model.YieldCurve;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Reusable institutional fixed-income sample scenarios for CLI verification,
 * benchmarking, and REST API demonstration.
 */
public final class SampleBondCatalog {

    private SampleBondCatalog() {
    }

    public static List<BatchPricingItem> coreArchetypes() {
        LocalDate settlement = LocalDate.of(2026, 6, 15);

        // 1. Par bullet bond on coupon date (30/360 US)
        BondTermSheet parBullet = BondTermSheet.builder("YUBI-CORP-AAA-2031")
                .faceValue(1000)
                .issueDate(LocalDate.of(2026, 6, 15))
                .maturityDate(LocalDate.of(2031, 6, 15))
                .couponRate(0.085)
                .frequency(CouponFrequency.SEMI_ANNUAL)
                .dayCount(DayCountConvention.Thirty360Us.INSTANCE)
                .businessDayConvention(BusinessDayConvention.MODIFIED_FOLLOWING)
                .calendar(HolidayCalendar.indianDebtMarket())
                .build();

        // 2. Step-up corporate NCD with short front stub & ACT/ACT_ICMA
        BondTermSheet stepUpStub = BondTermSheet.builder("YUBI-STEPUP-NCD-2030")
                .faceValue(1000)
                .issueDate(LocalDate.of(2026, 4, 10))
                .firstCouponDate(LocalDate.of(2026, 9, 15))
                .maturityDate(LocalDate.of(2030, 9, 15))
                .couponRate(0.080)
                .frequency(CouponFrequency.SEMI_ANNUAL)
                .dayCount(DayCountConvention.ActualActualIcma.INSTANCE)
                .businessDayConvention(BusinessDayConvention.FOLLOWING)
                .calendar(HolidayCalendar.indianDebtMarket())
                .couponSteps(List.of(
                        new CouponStep(LocalDate.of(2028, 9, 15), BigDecimal.valueOf(0.0925))
                ))
                .build();

        // 3. Amortizing / sinkable infrastructure bond (ACT/365F)
        BondTermSheet amortizingInfra = BondTermSheet.builder("YUBI-INFRA-AMORT-2029")
                .faceValue(1000)
                .issueDate(LocalDate.of(2025, 12, 15))
                .maturityDate(LocalDate.of(2029, 12, 15))
                .couponRate(0.091)
                .frequency(CouponFrequency.SEMI_ANNUAL)
                .dayCount(DayCountConvention.Actual365Fixed.INSTANCE)
                .amortizationSchedule(List.of(
                        new AmortizationStep(LocalDate.of(2027, 12, 15), BigDecimal.valueOf(250)),
                        new AmortizationStep(LocalDate.of(2028, 12, 15), BigDecimal.valueOf(250)),
                        new AmortizationStep(LocalDate.of(2029, 12, 15), BigDecimal.valueOf(500))
                ))
                .build();

        // 4. Zero-coupon discount bond solved from clean market price
        BondTermSheet zeroCoupon = BondTermSheet.builder("YUBI-ZERO-2028")
                .faceValue(1000)
                .issueDate(LocalDate.of(2025, 1, 15))
                .maturityDate(LocalDate.of(2028, 1, 15))
                .couponRate(0.0)
                .frequency(CouponFrequency.ZERO)
                .dayCount(DayCountConvention.ActualActualIsda.INSTANCE)
                .build();

        // 5. Ex-dividend sovereign-style bond priced off an interpolated zero curve + credit spread
        BondTermSheet exDivCurveBond = BondTermSheet.builder("YUBI-EXDIV-CURVE-2032")
                .faceValue(1000)
                .issueDate(LocalDate.of(2025, 6, 20))
                .maturityDate(LocalDate.of(2032, 6, 20))
                .couponRate(0.075)
                .frequency(CouponFrequency.SEMI_ANNUAL)
                .dayCount(DayCountConvention.Actual365Fixed.INSTANCE)
                .exDividendDays(10)
                .build();

        YieldCurve sovereignCurve = new YieldCurve(List.of(
                new YieldCurve.CurvePoint(0.5, 0.0640),
                new YieldCurve.CurvePoint(1.0, 0.0655),
                new YieldCurve.CurvePoint(3.0, 0.0685),
                new YieldCurve.CurvePoint(5.0, 0.0710),
                new YieldCurve.CurvePoint(10.0, 0.0735)
        ), false);

        return List.of(
                new BatchPricingItem(parBullet, MarketDataSnapshot.fromYield(settlement, 0.085)),
                new BatchPricingItem(stepUpStub, MarketDataSnapshot.fromYield(settlement, 0.0875)),
                new BatchPricingItem(amortizingInfra, MarketDataSnapshot.fromCleanPrice(settlement, BigDecimal.valueOf(1012.50))),
                new BatchPricingItem(zeroCoupon, MarketDataSnapshot.fromCleanPrice(settlement, BigDecimal.valueOf(882.40))),
                new BatchPricingItem(exDivCurveBond, MarketDataSnapshot.fromCurve(settlement, sovereignCurve, BigDecimal.valueOf(115)))
        );
    }

    public static List<BatchPricingItem> generateSyntheticPortfolio(int count) {
        List<BatchPricingItem> base = coreArchetypes();
        List<BatchPricingItem> items = new ArrayList<>(count);
        LocalDate baseSettlement = LocalDate.of(2026, 6, 15);
        for (int i = 0; i < count; i++) {
            BatchPricingItem template = base.get(i % base.size());
            double yieldShift = ((i % 41) - 20) * 0.0005;
            BondTermSheet ts = BondTermSheet.builder(template.termSheet().instrumentId() + "-" + i)
                    .faceValue(template.termSheet().faceValue())
                    .issueDate(template.termSheet().issueDate())
                    .maturityDate(template.termSheet().maturityDate())
                    .couponRate(template.termSheet().couponRate())
                    .frequency(template.termSheet().frequency())
                    .dayCount(template.termSheet().dayCount())
                    .businessDayConvention(template.termSheet().businessDayConvention())
                    .calendar(template.termSheet().calendar())
                    .firstCouponDate(template.termSheet().firstCouponDate())
                    .penultimateCouponDate(template.termSheet().penultimateCouponDate())
                    .exDividendDays(template.termSheet().exDividendDays())
                    .couponSteps(template.termSheet().couponSteps())
                    .amortizationSchedule(template.termSheet().amortizationSchedule())
                    .build();

            MarketDataSnapshot md = (i % 3 == 0)
                    ? MarketDataSnapshot.fromCleanPrice(baseSettlement, BigDecimal.valueOf(965.0 + (i % 70)))
                    : MarketDataSnapshot.fromYield(baseSettlement, Math.max(0.02, 0.075 + yieldShift));
            items.add(new BatchPricingItem(ts, md));
        }
        return items;
    }

    public static ElasticityModel sampleOrderBookElasticity() {
        return new ElasticityModel.OrderBookDemand(List.of(
                new ElasticityModel.OrderBookDemand.OrderBid("HDFC-MF", BigDecimal.valueOf(1008.00), BigDecimal.valueOf(250)),
                new ElasticityModel.OrderBookDemand.OrderBid("SBI-TREASURY", BigDecimal.valueOf(1004.50), BigDecimal.valueOf(400)),
                new ElasticityModel.OrderBookDemand.OrderBid("ICICI-PRU", BigDecimal.valueOf(1000.00), BigDecimal.valueOf(600)),
                new ElasticityModel.OrderBookDemand.OrderBid("NIPPON-DEBT", BigDecimal.valueOf(996.00), BigDecimal.valueOf(750)),
                new ElasticityModel.OrderBookDemand.OrderBid("KOTAK-WM", BigDecimal.valueOf(991.50), BigDecimal.valueOf(900))
        ));
    }
}
