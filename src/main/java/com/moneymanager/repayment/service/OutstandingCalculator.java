package com.moneymanager.repayment.service;

import java.math.BigDecimal;

public final class OutstandingCalculator {
    private OutstandingCalculator() {
    }

    public static BigDecimal remaining(BigDecimal originalAmount, BigDecimal repaid) {
        BigDecimal remaining = originalAmount.subtract(repaid);
        if (remaining.signum() < 0) {
            throw new IllegalStateException("Repayments exceed original transaction amount");
        }
        return remaining;
    }
}