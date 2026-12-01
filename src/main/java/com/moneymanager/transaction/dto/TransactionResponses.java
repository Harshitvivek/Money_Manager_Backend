package com.moneymanager.transaction.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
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
                                      TransactionStatus status, int revision, Instant createdAt, Instant updatedAt,
                                      @JsonInclude(JsonInclude.Include.NON_NULL) Long operationId,
                                      @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal ownExpenseAmount,
                                      @JsonInclude(JsonInclude.Include.NON_NULL) List<FinancialComponent> components) {
        public TransactionResponse(Long id, TransactionType type, BigDecimal amount, LocalDate transactionDate,
                                   Long sourceAccountId, Long destinationAccountId, Long personAccountId,
                                   Long categoryId, LocalDate dueDate, String description, String notes,
                                   TransactionStatus status, int revision, Instant createdAt, Instant updatedAt) {
            this(id, type, amount, transactionDate, sourceAccountId, destinationAccountId, personAccountId, categoryId,
                    dueDate, description, notes, status, revision, createdAt, updatedAt, null, null, null);
        }

        public TransactionResponse withOperation(Long operationId, BigDecimal ownExpenseAmount,
                                                 List<FinancialComponent> components) {
            return new TransactionResponse(id, type, amount, transactionDate, sourceAccountId, destinationAccountId,
                    personAccountId, categoryId, dueDate, description, notes, status, revision, createdAt, updatedAt,
                    operationId, ownExpenseAmount, components);
        }
    }

    /**
     * One classified part of a server-managed operation. MONEY/PERSON parts carry an account and a signed ledger
     * movement; an EXPENSE part carries the owner's reportable expense amount and its category.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record FinancialComponent(String kind, Long accountId, Long categoryId, BigDecimal signedAmount,
                                     BigDecimal amount, String debtRef) {}

    public record TransactionPage(List<TransactionResponse> items, int page, int size, long totalElements, int totalPages) {}
}