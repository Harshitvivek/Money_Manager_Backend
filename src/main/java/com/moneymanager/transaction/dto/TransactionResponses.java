package com.moneymanager.transaction.dto;

import com.moneymanager.transaction.entity.TransactionStatus;
import com.moneymanager.transaction.entity.TransactionType;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public final class TransactionResponses {
    private TransactionResponses() {
    }

    public record TransactionResponse(Long id, TransactionType type, BigDecimal amount, LocalDate transactionDate,
                                      Long sourceAccountId, Long destinationAccountId, Long personAccountId,
                                      Long categoryId, LocalDate dueDate, String description, String notes,
                                      TransactionStatus status, int revision, Instant createdAt, Instant updatedAt) {}
    public record TransactionPage(List<TransactionResponse> items, int page, int size, long totalElements, int totalPages) {}
}