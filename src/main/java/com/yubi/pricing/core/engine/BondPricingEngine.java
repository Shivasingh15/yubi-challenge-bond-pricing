package com.yubi.pricing.core.engine;

import com.yubi.pricing.core.convention.CouponFrequency;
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
    private static final double CONVERGENCE_RESIDUAL_TOL = 1e-7;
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

        AccruedState accruedState = computeAccruedInterest(termSheet, fullSchedule, activeFlows, settlement);
        BigDecimal accruedInterest = accruedState.accruedInterest();
        int excludedCouponPeriodIndex = accruedState.excludedCouponPeriodIndex();

        int freq = termSheet.frequency() == CouponFrequency.ZERO ? 1 : termSheet.frequency().paymentsPerYear();
        ValuationVectors vectors = buildValuationVectors(
                termSheet, fullSchedule, activeFlows, settlement, excludedCouponPeriodIndex);

        if (marketData.yieldCurve() != null) {
            YieldCurve curve = marketData.yieldCurve();
            double spreadDecimal = marketData.creditSpreadBps().doubleValue() / 10_000.0;

            if (curve.isFlat() && !curve.continuousCompounding()) {
                double ytm = curve.rateAt(1.0) + spreadDecimal;
                return buildResultFromYield(
                        termSheet, fullSchedule, vectors, accruedInterest, ytm, freq, "DIRECT_YIELD", 0);
            }

            double curveDirty = priceOnCurve(vectors, curve, spreadDecimal, freq);
            SolveOutcome solved = solveYield(vectors, curveDirty, freq, termSheet.couponRate().doubleValue());
            String methodPrefix = curve.continuousCompounding() ? "CURVE_CONT+" : "CURVE+";
            return buildResultFromComputedDirty(
                    termSheet, fullSchedule, vectors, accruedInterest, curveDirty,
                    solved.yield(), freq, methodPrefix + solved.method(), solved.iterations());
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

    private AccruedState computeAccruedInterest(
            BondTermSheet termSheet,
            List<CashFlow> fullSchedule,
            List<CashFlow> activeFlows,
            LocalDate settlement
    ) {
        if (termSheet.frequency() == CouponFrequency.ZERO) {
            return new AccruedState(BigDecimal.ZERO, -1);
        }

        CashFlow enclosingCoupon = activeFlows.stream()
                .filter(cf -> cf.couponRate().compareTo(BigDecimal.ZERO) > 0 || cf.couponAmount().compareTo(BigDecimal.ZERO) > 0)
                .findFirst()
                .orElse(null);
        if (enclosingCoupon == null) {
            return new AccruedState(BigDecimal.ZERO, -1);
        }

        // Locate all sub-flows in fullSchedule belonging to this coupon cycle
        int couponIdx = enclosingCoupon.periodIndex();
        int cycleStartPos = 0;
        for (int i = couponIdx - 2; i >= 0; i--) {
            CashFlow prior = fullSchedule.get(i);
            if (prior.couponRate().compareTo(BigDecimal.ZERO) > 0 || prior.couponAmount().compareTo(BigDecimal.ZERO) > 0) {
                cycleStartPos = i + 1;
                break;
            }
        }
        LocalDate cycleStart = fullSchedule.get(cycleStartPos).unadjustedStart();
        LocalDate cycleEnd = enclosingCoupon.unadjustedEnd();

        if (!settlement.isAfter(cycleStart)) {
            return new AccruedState(BigDecimal.ZERO, -1);
        }

        int freq = termSheet.frequency().paymentsPerYear();
        int months = termSheet.frequency().monthsPerPeriod();
        boolean isFirst = (cycleStartPos == 0);
        boolean isLast = (couponIdx == fullSchedule.size());
        boolean isStub = enclosingCoupon.stubPeriod();
        LocalDate accrualAsOf = settlement.isAfter(cycleEnd) ? cycleEnd : settlement;

        boolean exDividend = termSheet.exDividendDays() > 0
                && !settlement.isBefore(enclosingCoupon.paymentDate().minusDays(termSheet.exDividendDays()));

        BigDecimal couponRate = enclosingCoupon.couponRate();

        if (exDividend) {
            BigDecimal remainingAccrual = BigDecimal.ZERO;
            for (int i = cycleStartPos; i < couponIdx; i++) {
                CashFlow sub = fullSchedule.get(i);
                if (!sub.unadjustedEnd().isAfter(accrualAsOf)) {
                    continue;
                }
                LocalDate subStart = accrualAsOf.isAfter(sub.unadjustedStart()) ? accrualAsOf : sub.unadjustedStart();
                LocalDate subEnd = sub.unadjustedEnd();
                BigDecimal subYf = CashFlowScheduleGenerator.computeSubPeriodYearFraction(
                        termSheet.dayCount(), subStart, subEnd, cycleStart, cycleEnd,
                        months, freq, isFirst, isLast, isStub);
                BigDecimal notional = sub.remainingNotionalAfter().add(sub.principalAmount(), MC);
                remainingAccrual = remainingAccrual.add(notional.multiply(couponRate, MC).multiply(subYf, MC), MC);
            }
            return new AccruedState(remainingAccrual.negate(), enclosingCoupon.periodIndex());
        }

        BigDecimal accrued = BigDecimal.ZERO;
        for (int i = cycleStartPos; i < couponIdx; i++) {
            CashFlow sub = fullSchedule.get(i);
            if (!accrualAsOf.isAfter(sub.unadjustedStart())) {
                break;
            }
            LocalDate subEnd = accrualAsOf.isBefore(sub.unadjustedEnd()) ? accrualAsOf : sub.unadjustedEnd();
            BigDecimal subYf = CashFlowScheduleGenerator.computeSubPeriodYearFraction(
                    termSheet.dayCount(), sub.unadjustedStart(), subEnd, cycleStart, cycleEnd,
                    months, freq, isFirst, isLast, isStub);
            BigDecimal notional = sub.remainingNotionalAfter().add(sub.principalAmount(), MC);
            accrued = accrued.add(notional.multiply(couponRate, MC).multiply(subYf, MC), MC);
        }
        return new AccruedState(accrued, -1);
    }

    private ValuationVectors buildValuationVectors(
            BondTermSheet termSheet,
            List<CashFlow> fullSchedule,
            List<CashFlow> activeFlows,
            LocalDate settlement,
            int excludedCouponPeriodIndex
    ) {
        int n = activeFlows.size();
        double[] amounts = new double[n];
        double[] timesYears = new double[n];
        double[] curveTenors = new double[n];

        int freq = termSheet.frequency() == CouponFrequency.ZERO ? 1 : termSheet.frequency().paymentsPerYear();
        int months = termSheet.frequency().monthsPerPeriod();

        CashFlow first = activeFlows.getFirst();
        double firstPeriodWeight = computeRemainingSubPeriodYears(
                termSheet, fullSchedule, first, settlement, months, freq);

        for (int i = 0; i < n; i++) {
            CashFlow cf = activeFlows.get(i);
            BigDecimal cfAmt = (cf.periodIndex() == excludedCouponPeriodIndex)
                    ? cf.principalAmount()
                    : cf.totalAmount();
            amounts[i] = cfAmt.doubleValue();

            if (i == 0) {
                timesYears[i] = firstPeriodWeight;
            } else {
                timesYears[i] = timesYears[i - 1] + cf.yearFraction().doubleValue();
            }
            curveTenors[i] = timesYears[i];
        }

        return new ValuationVectors(amounts, timesYears, curveTenors);
    }

    private double computeRemainingSubPeriodYears(
            BondTermSheet termSheet,
            List<CashFlow> fullSchedule,
            CashFlow firstActive,
            LocalDate settlement,
            int months,
            int freq
    ) {
        if (termSheet.frequency() == CouponFrequency.ZERO) {
            LocalDate zeroEnd = firstActive.unadjustedEnd();
            if (!settlement.isBefore(zeroEnd)) {
                return 0.0;
            }
            return CashFlowScheduleGenerator.computeSubPeriodYearFraction(
                    termSheet.dayCount(), settlement, zeroEnd,
                    termSheet.issueDate(), termSheet.maturityDate(),
                    12, 1, true, false, true).doubleValue();
        }

        // Find enclosing coupon period bounds for consistent ICMA / 30-360 partial discounting
        int idx = firstActive.periodIndex() - 1;
        int cycleStartPos = idx;
        while (cycleStartPos > 0) {
            CashFlow prev = fullSchedule.get(cycleStartPos - 1);
            if (prev.couponRate().compareTo(BigDecimal.ZERO) > 0 || prev.couponAmount().compareTo(BigDecimal.ZERO) > 0) {
                break;
            }
            cycleStartPos--;
        }
        int cycleEndPos = idx;
        while (cycleEndPos < fullSchedule.size() - 1) {
            CashFlow cur = fullSchedule.get(cycleEndPos);
            if (cur.couponRate().compareTo(BigDecimal.ZERO) > 0 || cur.couponAmount().compareTo(BigDecimal.ZERO) > 0) {
                break;
            }
            cycleEndPos++;
        }

        LocalDate cycleStart = fullSchedule.get(cycleStartPos).unadjustedStart();
        CashFlow cycleEndCf = fullSchedule.get(cycleEndPos);
        LocalDate cycleEnd = cycleEndCf.unadjustedEnd();
        boolean isFirst = (cycleStartPos == 0);
        boolean isLast = (cycleEndPos == fullSchedule.size() - 1);
        boolean isStub = cycleEndCf.stubPeriod();

        LocalDate subEnd = firstActive.unadjustedEnd();
        if (!settlement.isBefore(subEnd)) {
            return 0.0;
        }
        LocalDate effectiveStart = settlement.isAfter(firstActive.unadjustedStart())
                ? settlement
                : firstActive.unadjustedStart();
        return CashFlowScheduleGenerator.computeSubPeriodYearFraction(
                termSheet.dayCount(), effectiveStart, subEnd,
                cycleStart, cycleEnd, months, freq, isFirst, isLast, isStub).doubleValue();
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
                double checkF = presentValueAtYield(vectors, nextY, freq) - targetDirty;
                if (Math.abs(checkF) <= Math.max(1.0, targetDirty) * CONVERGENCE_RESIDUAL_TOL) {
                    return new SolveOutcome(nextY, "NEWTON_RAPHSON", iter);
                }
            }
            y = nextY;
        }

        return solveWithBrent(vectors, targetDirty, freq, minYield);
    }

    /**
     * Bracketed Brent's method fallback with explicit post-loop residual verification.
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
                if (Math.abs(fb) <= Math.max(1.0, targetDirty) * CONVERGENCE_RESIDUAL_TOL) {
                    return new SolveOutcome(b, "NEWTON_THEN_BRENT", iter);
                }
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

        double maxAllowedResidual = Math.max(1.0, targetDirty) * CONVERGENCE_RESIDUAL_TOL;
        if (!Double.isFinite(fb) || Math.abs(fb) > maxAllowedResidual) {
            throw new IllegalStateException(
                    "Brent solver did not converge within " + MAX_BRENT_ITERATIONS + " iterations; residual=" + fb);
        }
        return new SolveOutcome(b, "NEWTON_THEN_BRENT", MAX_BRENT_ITERATIONS);
    }

    private record AccruedState(BigDecimal accruedInterest, int excludedCouponPeriodIndex) {
    }

    private record ValuationVectors(double[] amounts, double[] timesYears, double[] curveTenors) {
    }

    private record RiskMetrics(double macaulayDuration, double modifiedDuration, double convexity, double dv01) {
    }

    private record SolveOutcome(double yield, String method, int iterations) {
    }
}
