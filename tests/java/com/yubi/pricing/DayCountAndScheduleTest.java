package com.yubi.pricing;

import com.yubi.pricing.core.convention.BusinessDayConvention;
import com.yubi.pricing.core.convention.CouponFrequency;
import com.yubi.pricing.core.convention.DayCountConvention;
import com.yubi.pricing.core.convention.HolidayCalendar;
import com.yubi.pricing.core.model.AmortizationStep;
import com.yubi.pricing.core.model.BondTermSheet;
import com.yubi.pricing.core.model.CashFlow;
import com.yubi.pricing.core.model.CouponStep;
import com.yubi.pricing.core.schedule.CashFlowScheduleGenerator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class DayCountAndScheduleTest {

    @Test
    void actual360And365ShouldMatchExactDayCounts() {
        LocalDate start = LocalDate.of(2024, 1, 1);
        LocalDate end = LocalDate.of(2024, 7, 1); // 2024 is leap year: 31+29+31+30+31+30 = 182 days
        assertThat(DayCountConvention.Actual360.INSTANCE.yearFraction(start, end).doubleValue())
                .isCloseTo(182.0 / 360.0, within(1e-12));
        assertThat(DayCountConvention.Actual365Fixed.INSTANCE.yearFraction(start, end).doubleValue())
                .isCloseTo(182.0 / 365.0, within(1e-12));
    }

    @Test
    void actualActualIsdaShouldSplitAcrossLeapAndNonLeapYears() {
        LocalDate start = LocalDate.of(2023, 7, 1);
        LocalDate end = LocalDate.of(2024, 7, 1);
        // 184 days in 2023 (365-day year) + 182 days in 2024 (366-day year)
        double expected = 184.0 / 365.0 + 182.0 / 366.0;
        assertThat(DayCountConvention.ActualActualIsda.INSTANCE.yearFraction(start, end).doubleValue())
                .isCloseTo(expected, within(1e-12));
    }

    @Test
    void thirty360UsAndEuroShouldRespectMonthEndRules() {
        LocalDate jan31 = LocalDate.of(2025, 1, 31);
        LocalDate mar31 = LocalDate.of(2025, 3, 31);
        assertThat(DayCountConvention.Thirty360Us.INSTANCE.yearFraction(jan31, mar31).doubleValue())
                .isCloseTo(60.0 / 360.0, within(1e-12));
        assertThat(DayCountConvention.ThirtyE360.INSTANCE.yearFraction(jan31, mar31).doubleValue())
                .isCloseTo(60.0 / 360.0, within(1e-12));

        LocalDate feb28 = LocalDate.of(2025, 2, 28);
        LocalDate mar31_2 = LocalDate.of(2025, 3, 31);
        // US: D1=30 (EOM Feb) and D2=31 -> D2 becomes 30 => 30 days
        assertThat(DayCountConvention.Thirty360Us.INSTANCE.yearFraction(feb28, mar31_2).doubleValue())
                .isCloseTo(30.0 / 360.0, within(1e-12));
        // Eurobond: D1 stays 28, D2 becomes 30 => 32 days
        assertThat(DayCountConvention.ThirtyE360.INSTANCE.yearFraction(feb28, mar31_2).doubleValue())
                .isCloseTo(32.0 / 360.0, within(1e-12));
    }

    @Test
    void modifiedFollowingShouldRollBackAtMonthEnd() {
        HolidayCalendar cal = HolidayCalendar.weekendOnly();
        LocalDate saturdayMay31 = LocalDate.of(2025, 5, 31);
        assertThat(cal.adjust(saturdayMay31, BusinessDayConvention.FOLLOWING))
                .isEqualTo(LocalDate.of(2025, 6, 2));
        assertThat(cal.adjust(saturdayMay31, BusinessDayConvention.MODIFIED_FOLLOWING))
                .isEqualTo(LocalDate.of(2025, 5, 30));
        assertThat(cal.adjust(saturdayMay31, BusinessDayConvention.PRECEDING))
                .isEqualTo(LocalDate.of(2025, 5, 30));
    }

    @Test
    void scheduleShouldHandleShortStubStepUpAndAmortizationConservation() {
        BondTermSheet ts = BondTermSheet.builder("TEST-COMPLEX-01")
                .faceValue(1000)
                .issueDate(LocalDate.of(2026, 4, 15))
                .firstCouponDate(LocalDate.of(2026, 6, 15))
                .maturityDate(LocalDate.of(2028, 6, 15))
                .couponRate(0.08)
                .frequency(CouponFrequency.SEMI_ANNUAL)
                .dayCount(DayCountConvention.ActualActualIcma.INSTANCE)
                .couponSteps(List.of(new CouponStep(LocalDate.of(2027, 6, 15), BigDecimal.valueOf(0.10))))
                .amortizationSchedule(List.of(
                        new AmortizationStep(LocalDate.of(2027, 6, 15), BigDecimal.valueOf(400)),
                        new AmortizationStep(LocalDate.of(2028, 6, 15), BigDecimal.valueOf(600))
                ))
                .build();

        List<CashFlow> flows = CashFlowScheduleGenerator.generate(ts);
        assertThat(flows).hasSize(5);
        assertThat(flows.getFirst().stubPeriod()).isTrue();
        assertThat(flows.get(0).couponRate()).isEqualByComparingTo("0.08");
        assertThat(flows.get(2).couponRate()).isEqualByComparingTo("0.10");
        assertThat(flows.get(2).remainingNotionalAfter()).isEqualByComparingTo("600");
        assertThat(flows.getLast().remainingNotionalAfter()).isEqualByComparingTo("0");

        BigDecimal totalPrincipal = flows.stream()
                .map(CashFlow::principalAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(totalPrincipal).isEqualByComparingTo("1000");
    }

    @Test
    void offCycleAmortizationDatesShouldEmitOnExactDateAndSplitCouponAccrual() {
        BondTermSheet ts = BondTermSheet.builder("OFF-CYCLE-AMORT")
                .faceValue(1000)
                .issueDate(LocalDate.of(2026, 1, 1))
                .maturityDate(LocalDate.of(2027, 1, 1))
                .couponRate(0.08)
                .frequency(CouponFrequency.ANNUAL)
                .dayCount(DayCountConvention.Actual365Fixed.INSTANCE)
                .businessDayConvention(BusinessDayConvention.UNADJUSTED)
                .amortizationSchedule(List.of(
                        new AmortizationStep(LocalDate.of(2026, 7, 1), BigDecimal.valueOf(500))
                ))
                .build();

        List<CashFlow> flows = CashFlowScheduleGenerator.generate(ts);
        assertThat(flows).hasSize(2);
        assertThat(flows.get(0).paymentDate()).isEqualTo(LocalDate.of(2026, 7, 1));
        assertThat(flows.get(0).principalAmount()).isEqualByComparingTo("500");
        assertThat(flows.get(0).couponAmount()).isEqualByComparingTo("0");
        assertThat(flows.get(1).paymentDate()).isEqualTo(LocalDate.of(2027, 1, 1));
        assertThat(flows.get(1).principalAmount()).isEqualByComparingTo("500");

        // 181 days on 1000 + 184 days on 500 at 8% ACT/365F
        double expectedCoupon = 1000.0 * 0.08 * (181.0 / 365.0) + 500.0 * 0.08 * (184.0 / 365.0);
        assertThat(flows.get(1).couponAmount().doubleValue()).isCloseTo(expectedCoupon, within(1e-5));
    }

    @Test
    void monthEndCouponScheduleShouldPreserveEndOfMonthDates() {
        BondTermSheet aprilEom = BondTermSheet.builder("EOM-APRIL")
                .faceValue(1000)
                .issueDate(LocalDate.of(2026, 4, 30))
                .maturityDate(LocalDate.of(2028, 4, 30))
                .couponRate(0.07)
                .frequency(CouponFrequency.SEMI_ANNUAL)
                .dayCount(DayCountConvention.Thirty360Us.INSTANCE)
                .businessDayConvention(BusinessDayConvention.UNADJUSTED)
                .build();

        List<CashFlow> flows = CashFlowScheduleGenerator.generate(aprilEom);
        assertThat(flows).hasSize(4);
        assertThat(flows.get(0).unadjustedEnd()).isEqualTo(LocalDate.of(2026, 10, 31));
        assertThat(flows.get(1).unadjustedEnd()).isEqualTo(LocalDate.of(2027, 4, 30));
        assertThat(flows.get(2).unadjustedEnd()).isEqualTo(LocalDate.of(2027, 10, 31));
        assertThat(flows.get(3).unadjustedEnd()).isEqualTo(LocalDate.of(2028, 4, 30));
    }
}
