package com.moneymanager.repayment.dto;

import com.moneymanager.transaction.entity.TransactionType;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public final class RepaymentResponses {
    private RepaymentResponses() {
    }

    public enum OutstandingStatus {
        ACTIVE, PARTIALLY_REPAID, FULLY_REPAID
    }

    public record RepaymentResponse(Long id, Long originalTransactionId, Long repaymentTransactionId,
                                    TransactionType type, BigDecimal amount, Long accountId, Long personAccountId,
                                    LocalDate transactionDate, String description, Instant createdAt) {}
    public record RepaymentPage(List<RepaymentResponse> items, int page, int size, long totalElements, int totalPages) {}
    public record OutstandingResponse(Long originalTransactionId, TransactionType type, BigDecimal originalAmount,
                                      BigDecimal totalRepaid, BigDecimal remainingAmount, Long personAccountId,
                                      String personAccountName, LocalDate transactionDate, LocalDate dueDate,
                                      OutstandingStatus status, boolean overdue) {}
    public record OutstandingPage(List<OutstandingResponse> items, int page, int size, long totalElements, int totalPages) {}
}