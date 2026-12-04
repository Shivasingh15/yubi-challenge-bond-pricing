package com.yubi.pricing.api;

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
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * REST API request/response DTOs and validated domain mappers.
 */
public final class BondPricingDto {

    private BondPricingDto() {
    }

    private static <T> T requireParam(T value, String fieldName) {
        if (value == null) {
            throw new IllegalArgumentException(fieldName + " is required");
        }
        return value;
    }

    public record CouponStepInput(
            @NotNull LocalDate effectiveDate,
            @NotNull @PositiveOrZero BigDecimal annualRate
    ) {
    }

    public record AmortizationStepInput(
            @NotNull LocalDate paymentDate,
            @NotNull @Positive BigDecimal principalAmount
    ) {
    }

    public record TermSheetInput(
            @NotBlank String instrumentId,
            @NotNull @Positive BigDecimal faceValue,
            @NotNull LocalDate issueDate,
            @NotNull LocalDate maturityDate,
            @NotNull @PositiveOrZero BigDecimal couponRate,
            @NotNull CouponFrequency frequency,
            @NotBlank String dayCount,
            BusinessDayConvention businessDayConvention,
            String calendarCode,
            Set<LocalDate> customHolidays,
            LocalDate firstCouponDate,
            LocalDate penultimateCouponDate,
            Integer exDividendDays,
            @Valid List<CouponStepInput> couponSteps,
            @Valid List<AmortizationStepInput> amortizationSchedule
    ) {
        public BondTermSheet toDomain() {
            List<CouponStep> steps = couponSteps == null ? List.of() : couponSteps.stream()
                    .map(s -> new CouponStep(s.effectiveDate(), s.annualRate()))
                    .toList();
            List<AmortizationStep> amort = amortizationSchedule == null ? List.of() : amortizationSchedule.stream()
                    .map(a -> new AmortizationStep(a.paymentDate(), a.principalAmount()))
                    .toList();
            HolidayCalendar cal = HolidayCalendar.fromCode(
                    calendarCode, customHolidays == null ? Set.of() : customHolidays);
            return new BondTermSheet(
                    instrumentId,
                    faceValue,
                    issueDate,
                    maturityDate,
                    couponRate,
                    frequency,
                    DayCountConvention.fromCode(dayCount),
                    businessDayConvention,
                    cal,
                    firstCouponDate,
                    penultimateCouponDate,
                    exDividendDays == null ? 0 : exDividendDays,
                    steps,
                    amort
            );
        }
    }

    public record CurvePointInput(double tenorYears, double zeroRate) {
    }

    public record MarketDataInput(
            @NotNull LocalDate settlementDate,
            Double flatYield,
            List<CurvePointInput> yieldCurvePoints,
            Boolean continuousCompounding,
            BigDecimal creditSpreadBps,
            BigDecimal quotedCleanPrice,
            BigDecimal quotedDirtyPrice
    ) {
        public MarketDataSnapshot toDomain() {
            if (flatYield != null && yieldCurvePoints != null && !yieldCurvePoints.isEmpty()) {
                throw new IllegalArgumentException("Supply either flatYield or yieldCurvePoints, not both");
            }
            YieldCurve curve = null;
            if (yieldCurvePoints != null && !yieldCurvePoints.isEmpty()) {
                List<YieldCurve.CurvePoint> pts = yieldCurvePoints.stream()
                        .map(p -> new YieldCurve.CurvePoint(p.tenorYears(), p.zeroRate()))
                        .toList();
                curve = new YieldCurve(pts, Boolean.TRUE.equals(continuousCompounding));
            } else if (flatYield != null) {
                curve = new YieldCurve(
                        List.of(new YieldCurve.CurvePoint(1.0, flatYield)),
                        Boolean.TRUE.equals(continuousCompounding));
            }
            return new MarketDataSnapshot(
                    settlementDate,
                    curve,
                    creditSpreadBps,
                    quotedCleanPrice,
                    quotedDirtyPrice
            );
        }
    }

    public record SinglePriceRequest(
            @NotNull @Valid TermSheetInput termSheet,
            @NotNull @Valid MarketDataInput marketData
    ) {
        public BatchPricingItem toBatchItem() {
            return new BatchPricingItem(termSheet.toDomain(), marketData.toDomain());
        }
    }

    public record BatchPriceRequest(
            @NotEmpty @Valid List<SinglePriceRequest> items,
            Integer threads
    ) {
    }

    public record OrderBidInput(
            @NotBlank String investorId,
            @NotNull @Positive BigDecimal limitCleanPrice,
            @NotNull @Positive BigDecimal quantity
    ) {
    }

    public record ElasticityRequest(
            @NotNull @Valid TermSheetInput termSheet,
            @NotNull @Valid MarketDataInput marketData,
            @NotBlank String modelType,
            BigDecimal basePrice,
            BigDecimal baseQuantity,
            BigDecimal elasticityCoefficient,
            BigDecimal interceptQuantity,
            BigDecimal slopePerUnitPrice,
            @Valid List<OrderBidInput> orderBids,
            @NotNull @Positive BigDecimal targetIssuanceQuantity
    ) {
        public ElasticityModel toModel() {
            return switch (modelType.trim().toUpperCase()) {
                case "CONSTANT_ELASTICITY", "ISO_ELASTIC" -> new ElasticityModel.ConstantElasticity(
                        requireParam(basePrice, "basePrice"),
                        requireParam(baseQuantity, "baseQuantity"),
                        requireParam(elasticityCoefficient, "elasticityCoefficient"));
                case "LINEAR" -> new ElasticityModel.LinearDemand(
                        requireParam(interceptQuantity, "interceptQuantity"),
                        requireParam(slopePerUnitPrice, "slopePerUnitPrice"));
                case "ORDER_BOOK" -> new ElasticityModel.OrderBookDemand(
                        requireParam(orderBids, "orderBids").stream()
                                .map(b -> new ElasticityModel.OrderBookDemand.OrderBid(
                                        b.investorId(), b.limitCleanPrice(), b.quantity()))
                                .toList());
                default -> throw new IllegalArgumentException("Unsupported elasticity modelType: " + modelType);
            };
        }
    }

    public record ApiError(int status, String error, String message) {
    }
}
