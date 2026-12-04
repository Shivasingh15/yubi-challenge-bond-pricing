package com.yubi.pricing.core.model;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Deterministic zero-coupon yield curve supporting both flat yields and
 * piecewise-linearly interpolated tenor-rate structures.
 */
public record YieldCurve(List<CurvePoint> points, boolean continuousCompounding) {

    public record CurvePoint(double tenorYears, double zeroRate) implements Comparable<CurvePoint> {
        public CurvePoint {
            if (tenorYears < 0.0 || !Double.isFinite(tenorYears)) {
                throw new IllegalArgumentException("tenorYears must be finite and non-negative: " + tenorYears);
            }
            if (!Double.isFinite(zeroRate) || zeroRate <= -0.95) {
                throw new IllegalArgumentException("zeroRate must be finite and > -0.95: " + zeroRate);
            }
        }

        @Override
        public int compareTo(CurvePoint other) {
            return Double.compare(this.tenorYears, other.tenorYears);
        }
    }

    public YieldCurve {
        Objects.requireNonNull(points, "points must not be null");
        if (points.isEmpty()) {
            throw new IllegalArgumentException("YieldCurve must contain at least one CurvePoint");
        }
        points = points.stream().sorted(Comparator.naturalOrder()).toList();
        for (int i = 1; i < points.size(); i++) {
            if (Math.abs(points.get(i).tenorYears() - points.get(i - 1).tenorYears()) < 1e-12) {
                throw new IllegalArgumentException(
                        "Duplicate yield curve tenor is ambiguous: " + points.get(i).tenorYears());
            }
        }
    }

    public static YieldCurve flat(double annualRate) {
        return new YieldCurve(List.of(new CurvePoint(1.0, annualRate)), false);
    }

    public static YieldCurve flat(BigDecimal annualRate) {
        return flat(annualRate.doubleValue());
    }

    public boolean isFlat() {
        return points.size() == 1;
    }

    /**
     * Linearly interpolates the zero rate at {@code tenorYears} with flat extrapolation at bounds.
     */
    public double rateAt(double tenorYears) {
        if (tenorYears <= points.getFirst().tenorYears()) {
            return points.getFirst().zeroRate();
        }
        if (tenorYears >= points.getLast().tenorYears()) {
            return points.getLast().zeroRate();
        }
        for (int i = 0; i < points.size() - 1; i++) {
            CurvePoint left = points.get(i);
            CurvePoint right = points.get(i + 1);
            if (tenorYears >= left.tenorYears() && tenorYears <= right.tenorYears()) {
                double span = right.tenorYears() - left.tenorYears();
                if (span == 0.0) {
                    return right.zeroRate();
                }
                double weight = (tenorYears - left.tenorYears()) / span;
                return left.zeroRate() + weight * (right.zeroRate() - left.zeroRate());
            }
        }
        return points.getLast().zeroRate();
    }

    /**
     * Computes the discount factor at {@code tenorYears} plus an additive spread (in decimal, e.g., 0.015 for 150 bps).
     */
    public double discountFactor(double tenorYears, double spreadDecimal, int compoundingFrequency) {
        if (tenorYears <= 0.0) {
            return 1.0;
        }
        double effectiveRate = rateAt(tenorYears) + spreadDecimal;
        if (continuousCompounding) {
            return Math.exp(-effectiveRate * tenorYears);
        }
        int freq = Math.max(1, compoundingFrequency);
        return Math.pow(1.0 + effectiveRate / freq, -freq * tenorYears);
    }
}
