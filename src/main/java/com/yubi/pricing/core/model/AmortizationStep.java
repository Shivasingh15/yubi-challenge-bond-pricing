package com.yubi.pricing.core.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;

/**
 * Defines a scheduled principal amortization / sinking-fund repayment on {@code paymentDate}.
 */
public record AmortizationStep(LocalDate paymentDate, BigDecimal principalAmount) implements Comparable<AmortizationStep> {
    public AmortizationStep {
        Objects.requireNonNull(paymentDate, "paymentDate must not be null");
        Objects.requireNonNull(principalAmount, "principalAmount must not be null");
        if (principalAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Amortization principalAmount must be positive: " + principalAmount);
        }
    }

    @Override
    public int compareTo(AmortizationStep other) {
        return this.paymentDate.compareTo(other.paymentDate);
    }
}
