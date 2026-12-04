package com.yubi.pricing.core.engine;

import com.yubi.pricing.core.convention.CouponFrequency;
import com.yubi.pricing.core.convention.DayCountConvention;
import com.yubi.pricing.core.model.BondTermSheet;
import com.yubi.pricing.core.model.CashFlow;
import com.yubi.pricing.core.model.MarketDataSnapshot;
import com.yubi.pricing.core.model.PricingResult;
import com.yubi.pricing.core.model.YieldCurve;
import com.yubi.pricing.core.schedule.CashFlowScheduleGenerator;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;

/**
 * Stateless, deterministic, thread-safe fixed-income valuation engine.
 * <p>
 * Combines {@link BigDecimal} ({@link MathContext#DECIMAL128}, {@link RoundingMode#HALF_EVEN})
 * for monetary cash flows and accrued interest with bounded IEEE-754 {@code double}
 * root-finding (Newton-Raphson with Brent's method fallback) for sub-microsecond YTM inversion.
 */
public final class BondPricingEngine {

    private static final MathContext MC = MathContext.DECIMAL128;
    private static final int PRICE_SCALE = 6;
    private static final int METRIC_SCALE = 8;
    private static final double SOLVER_TOLERANCE = 1e-11;
    private static final int MAX_NEWTON_ITERATIONS = 30;
    private static final int MAX_BRENT_ITERATIONS = 100;

    public PricingResult price(BondTermSheet termSheet, MarketDataSnapshot marketData) {
        Objects.requireNonNull(termSheet, "termSheet must not be null");
        Objects.requireNonNull(marketData, "marketData must not be null");

        LocalDate settlement = marketData.settlementDate();
        if (settlement.isBefore(termSheet.issueDate())) {
            throw new IllegalArgumentException("settlementDate " + settlement + " precedes issueDate " + termSheet.issueDate());
        }
        if (!settlement.isBefore(termSheet.maturityDate())) {
            throw new IllegalArgumentException("settlementDate " + settlement + " must precede maturityDate " + termSheet.maturityDate());
        }

        List<CashFlow> fullSchedule = CashFlowScheduleGenerator.generate(termSheet);
        List<CashFlow> activeFlows = fullSchedule.stream()
                .filter(cf -> cf.paymentDate().isAfter(settlement))
                .toList();

        if (activeFlows.isEmpty()) {
            throw new IllegalStateException("No future cash flows remain after settlementDate " + settlement);
        }

        AccruedState accruedState = computeAccruedInterest(termSheet, activeFlows.getFirst(), settlement);
        BigDecimal accruedInterest = accruedState.accruedInterest();
        boolean firstCouponExcluded = accruedState.exDividend();

        int freq = termSheet.frequency() == CouponFrequency.ZERO ? 1 : termSheet.frequency().paymentsPerYear();
        ValuationVectors vectors = buildValuationVectors(termSheet, activeFlows, settlement, freq, firstCouponExcluded);

        if (marketData.yieldCurve() != null) {
            YieldCurve curve = marketData.yieldCurve();
            double spreadDecimal = marketData.creditSpreadBps().doubleValue() / 10_000.0;

            if (curve.isFlat()) {
                double ytm = curve.rateAt(1.0) + spreadDecimal;
                return buildResultFromYield(
                        termSheet, fullSchedule, vectors, accruedInterest, ytm, freq, "DIRECT_YIELD", 0);
            }

            double curveDirty = priceOnCurve(vectors, curve, spreadDecimal, freq);
            SolveOutcome solved = solveYield(vectors, curveDirty, freq, termSheet.couponRate().doubleValue());
            return buildResultFromComputedDirty(
                    termSheet, fullSchedule, vectors, accruedInterest, curveDirty,
                    solved.yield(), freq, "CURVE+" + solved.method(), solved.iterations());
        }

        BigDecimal targetDirty = marketData.quotedDirtyPrice() != null
                ? marketData.quotedDirtyPrice()
                : marketData.quotedCleanPrice().add(accruedInterest, MC);

        if (targetDirty.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Effective dirty price must be positive: " + targetDirty);
        }

        double targetDirtyDouble = targetDirty.doubleValue();
        SolveOutcome solved = solveYield(vectors, targetDirtyDouble, freq, termSheet.couponRate().doubleValue());
        return buildResultFromYield(
                termSheet, fullSchedule, vectors, accruedInterest, solved.yield(), freq, solved.method(), solved.iterations());
    }

    private PricingResult buildResultFromYield(
            BondTermSheet termSheet,
            List<CashFlow> schedule,
            ValuationVectors vectors,
            BigDecimal accruedInterest,
            double ytm,
            int freq,
            String method,
            int iterations
    ) {
        double dirtyDouble = presentValueAtYield(vectors, ytm, freq);
        return buildResultFromComputedDirty(
                termSheet, schedule, vectors, accruedInterest, dirtyDouble, ytm, freq, method, iterations);
    }

    private PricingResult buildResultFromComputedDirty(
            BondTermSheet termSheet,
            List<CashFlow> schedule,
            ValuationVectors vectors,
            BigDecimal accruedInterest,
            double dirtyDouble,
            double ytm,
            int freq,
            String method,
            int iterations
    ) {
        BigDecimal dirtyPrice = BigDecimal.valueOf(dirtyDouble).setScale(PRICE_SCALE, RoundingMode.HALF_EVEN);
        BigDecimal cleanPrice = dirtyPrice.subtract(accruedInterest, MC).setScale(PRICE_SCALE, RoundingMode.HALF_EVEN);

        RiskMetrics risk = computeRiskMetrics(vectors, ytm, freq, dirtyDouble);

        return new PricingResult(
                termSheet.instrumentId(),
                dirtyPrice,
                cleanPrice,
                accruedInterest.setScale(PRICE_SCALE, RoundingMode.HALF_EVEN),
                BigDecimal.valueOf(ytm).setScale(METRIC_SCALE, RoundingMode.HALF_EVEN),
                BigDecimal.valueOf(risk.macaulayDuration()).setScale(METRIC_SCALE, RoundingMode.HALF_EVEN),
                BigDecimal.valueOf(risk.modifiedDuration()).setScale(METRIC_SCALE, RoundingMode.HALF_EVEN),
                BigDecimal.valueOf(risk.convexity()).setScale(METRIC_SCALE, RoundingMode.HALF_EVEN),
                BigDecimal.valueOf(risk.dv01()).setScale(PRICE_SCALE, RoundingMode.HALF_EVEN),
                method,
                iterations,
                schedule
        );
    }

    private AccruedState computeAccruedInterest(BondTermSheet termSheet, CashFlow currentCf, LocalDate settlement) {
        if (termSheet.frequency() == CouponFrequency.ZERO) {
            return new AccruedState(BigDecimal.ZERO, false);
        }

        LocalDate periodStart = currentCf.unadjustedStart();
        LocalDate periodEnd = currentCf.unadjustedEnd();
        if (!settlement.isAfter(periodStart)) {
            return new AccruedState(BigDecimal.ZERO, false);
        }

        int freq = termSheet.frequency().paymentsPerYear();
        int months = termSheet.frequency().monthsPerPeriod();
        boolean isFirstStub = currentCf.stubPeriod() && currentCf.periodIndex() == 1;
        LocalDate refStart = isFirstStub ? periodEnd.minusMonths(months) : periodStart;
        LocalDate refEnd = (currentCf.stubPeriod() && !isFirstStub) ? periodStart.plusMonths(months) : periodEnd;

        boolean exDividend = termSheet.exDividendDays() > 0
                && !settlement.isBefore(currentCf.paymentDate().minusDays(termSheet.exDividendDays()));

        DayCountConvention dc = termSheet.dayCount();
        BigDecimal beginningNotional = currentCf.remainingNotionalAfter().add(currentCf.principalAmount(), MC);
        LocalDate accrualAsOf = settlement.isAfter(periodEnd) ? periodEnd : settlement;

        if (exDividend) {
            BigDecimal remainingYf = dc.yearFraction(accrualAsOf, periodEnd, refStart, refEnd, freq);
            BigDecimal negAccrued = beginningNotional
                    .multiply(currentCf.couponRate(), MC)
                    .multiply(remainingYf, MC)
                    .negate();
            return new AccruedState(negAccrued, true);
        }

        BigDecimal accruedYf = dc.yearFraction(periodStart, accrualAsOf, refStart, refEnd, freq);
        BigDecimal accrued = beginningNotional
                .multiply(currentCf.couponRate(), MC)
                .multiply(accruedYf, MC);
        return new AccruedState(accrued, false);
    }

    private ValuationVectors buildValuationVectors(
            BondTermSheet termSheet,
            List<CashFlow> activeFlows,
            LocalDate settlement,
            int freq,
            boolean firstCouponExcluded
    ) {
        int n = activeFlows.size();
        double[] amounts = new double[n];
        double[] timesYears = new double[n];
        double[] curveTenors = new double[n];

        CashFlow first = activeFlows.getFirst();
        double firstPeriodWeight;
        if (termSheet.frequency() == CouponFrequency.ZERO) {
            LocalDate zeroEnd = first.unadjustedEnd();
            firstPeriodWeight = settlement.isBefore(zeroEnd)
                    ? termSheet.dayCount().yearFraction(settlement, zeroEnd, termSheet.issueDate(), zeroEnd, 1).doubleValue()
                    : 0.0;
        } else {
            long fullDays = Math.max(1L, ChronoUnit.DAYS.between(first.unadjustedStart(), first.unadjustedEnd()));
            long remDays = Math.max(0L, ChronoUnit.DAYS.between(settlement, first.unadjustedEnd()));
            double ratio = Math.min(1.0, (double) remDays / (double) fullDays);
            double fullPeriodYears = first.yearFraction().doubleValue();
            firstPeriodWeight = ratio * fullPeriodYears;
        }

        for (int i = 0; i < n; i++) {
            CashFlow cf = activeFlows.get(i);
            BigDecimal cfAmt = (i == 0 && firstCouponExcluded) ? cf.principalAmount() : cf.totalAmount();
            amounts[i] = cfAmt.doubleValue();

            if (i == 0) {
                timesYears[i] = firstPeriodWeight;
            } else {
                timesYears[i] = timesYears[i - 1] + cf.yearFraction().doubleValue();
            }

            long daysToPay = Math.max(0L, ChronoUnit.DAYS.between(settlement, cf.paymentDate()));
            curveTenors[i] = daysToPay / 365.0;
        }

        return new ValuationVectors(amounts, timesYears, curveTenors);
    }

    private double presentValueAtYield(ValuationVectors vectors, double ytm, int freq) {
        double base = 1.0 + ytm / freq;
        if (base <= 0.0) {
            return Double.POSITIVE_INFINITY;
        }
        double pv = 0.0;
        double[] amounts = vectors.amounts();
        double[] times = vectors.timesYears();
        for (int i = 0; i < amounts.length; i++) {
            pv += amounts[i] * Math.pow(base, -freq * times[i]);
        }
        return pv;
    }

    private double presentValueDerivative(ValuationVectors vectors, double ytm, int freq) {
        double base = 1.0 + ytm / freq;
        if (base <= 0.0) {
            return Double.NaN;
        }
        double dpv = 0.0;
        double[] amounts = vectors.amounts();
        double[] times = vectors.timesYears();
        for (int i = 0; i < amounts.length; i++) {
            double t = times[i];
            dpv -= amounts[i] * t * Math.pow(base, -freq * t - 1.0);
        }
        return dpv;
    }

    private double priceOnCurve(ValuationVectors vectors, YieldCurve curve, double spreadDecimal, int freq) {
        double pv = 0.0;
        double[] amounts = vectors.amounts();
        double[] tenors = vectors.curveTenors();
        for (int i = 0; i < amounts.length; i++) {
            pv += amounts[i] * curve.discountFactor(tenors[i], spreadDecimal, freq);
        }
        return pv;
    }

    private RiskMetrics computeRiskMetrics(ValuationVectors vectors, double ytm, int freq, double dirtyPrice) {
        double base = 1.0 + ytm / freq;
        double weightedTimeSum = 0.0;
        double convexitySum = 0.0;
        double[] amounts = vectors.amounts();
        double[] times = vectors.timesYears();

        for (int i = 0; i < amounts.length; i++) {
            double t = times[i];
            double pv = amounts[i] * Math.pow(base, -freq * t);
            weightedTimeSum += t * pv;
            convexitySum += pv * t * (t + 1.0 / freq);
        }

        double macDur = dirtyPrice > 0.0 ? weightedTimeSum / dirtyPrice : 0.0;
        double modDur = macDur / base;
        double convexity = dirtyPrice > 0.0 ? convexitySum / (dirtyPrice * base * base) : 0.0;
        double dv01 = dirtyPrice * modDur * 0.0001;
        return new RiskMetrics(macDur, modDur, convexity, dv01);
    }

    private SolveOutcome solveYield(ValuationVectors vectors, double targetDirty, int freq, double initialGuess) {
        double y = Double.isFinite(initialGuess) && initialGuess > -0.5 && initialGuess < 2.0 ? initialGuess : 0.06;
        double minYield = -freq + 1e-4;

        for (int iter = 1; iter <= MAX_NEWTON_ITERATIONS; iter++) {
            double f = presentValueAtYield(vectors, y, freq) - targetDirty;
            if (Math.abs(f) < SOLVER_TOLERANCE) {
                return new SolveOutcome(y, "NEWTON_RAPHSON", iter);
            }
            double df = presentValueDerivative(vectors, y, freq);
            if (!Double.isFinite(df) || Math.abs(df) < 1e-12) {
                break;
            }
            double nextY = y - f / df;
            if (!Double.isFinite(nextY) || nextY <= minYield || nextY > 10.0) {
                break;
            }
            if (Math.abs(nextY - y) < SOLVER_TOLERANCE) {
                return new SolveOutcome(nextY, "NEWTON_RAPHSON", iter);
            }
            y = nextY;
        }

        return solveWithBrent(vectors, targetDirty, freq, minYield);
    }

    /**
     * Guaranteed bracketed Brent's method fallback when Newton-Raphson fails to converge.
     */
    private SolveOutcome solveWithBrent(ValuationVectors vectors, double targetDirty, int freq, double minYield) {
        double a = Math.max(minYield, -0.90);
        double b = 5.0;
        double fa = presentValueAtYield(vectors, a, freq) - targetDirty;
        double fb = presentValueAtYield(vectors, b, freq) - targetDirty;

        if (fa * fb > 0.0) {
            b = 25.0;
            fb = presentValueAtYield(vectors, b, freq) - targetDirty;
        }
        if (fa * fb > 0.0) {
            throw new IllegalArgumentException("Unable to bracket implied YTM for target dirty price: " + targetDirty);
        }

        double c = a;
        double fc = fa;
        double d = b - a;
        double e = d;

        for (int iter = 1; iter <= MAX_BRENT_ITERATIONS; iter++) {
            if (fb * fc > 0.0) {
                c = a;
                fc = fa;
                d = b - a;
                e = d;
            }
            if (Math.abs(fc) < Math.abs(fb)) {
                a = b;
                b = c;
                c = a;
                fa = fb;
                fb = fc;
                fc = fa;
            }

            double tol = 2.0 * 1e-14 * Math.abs(b) + SOLVER_TOLERANCE;
            double m = 0.5 * (c - b);
            if (Math.abs(m) <= tol || Math.abs(fb) < SOLVER_TOLERANCE) {
                return new SolveOutcome(b, "NEWTON_THEN_BRENT", iter);
            }

            if (Math.abs(e) >= tol && Math.abs(fa) > Math.abs(fb)) {
                double s = fb / fa;
                double p;
                double q;
                if (a == c) {
                    p = 2.0 * m * s;
                    q = 1.0 - s;
                } else {
                    q = fa / fc;
                    double r = fb / fc;
                    p = s * (2.0 * m * q * (q - r) - (b - a) * (r - 1.0));
                    q = (q - 1.0) * (r - 1.0) * (s - 1.0);
                }
                if (p > 0.0) {
                    q = -q;
                } else {
                    p = -p;
                }
                if (2.0 * p < Math.min(3.0 * m * q - Math.abs(tol * q), Math.abs(e * q))) {
                    e = d;
                    d = p / q;
                } else {
                    d = m;
                    e = d;
                }
            } else {
                d = m;
                e = d;
            }

            a = b;
            fa = fb;
            b += Math.abs(d) > tol ? d : (m > 0.0 ? tol : -tol);
            fb = presentValueAtYield(vectors, b, freq) - targetDirty;
        }

        return new SolveOutcome(b, "NEWTON_THEN_BRENT", MAX_BRENT_ITERATIONS);
    }

    private record AccruedState(BigDecimal accruedInterest, boolean exDividend) {
    }

    private record ValuationVectors(double[] amounts, double[] timesYears, double[] curveTenors) {
    }

    private record RiskMetrics(double macaulayDuration, double modifiedDuration, double convexity, double dv01) {
    }

    private record SolveOutcome(double yield, String method, int iterations) {
    }
}
