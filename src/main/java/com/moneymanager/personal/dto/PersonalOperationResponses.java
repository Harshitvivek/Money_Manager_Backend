package com.moneymanager.personal.dto;

import com.moneymanager.personal.entity.DebtDirection;
import com.moneymanager.personal.entity.PersonalOperationKind;
import com.moneymanager.transaction.dto.TransactionResponses.FinancialComponent;
import com.moneymanager.transaction.entity.TransactionStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import tools.jackson.databind.JsonNode;

public final class PersonalOperationResponses {
    private PersonalOperationResponses() {
    }

    public record PersonalOperationResponse(Long operationId, Long transactionId, PersonalOperationKind kind,
                                            int revision, TransactionStatus status, LocalDate transactionDate,
                                            BigDecimal paidAmount, BigDecimal ownExpenseAmount, String description,
                                            List<FinancialComponent> components, List<DebtReference> debts,
                                            Instant createdAt, Instant updatedAt) {}

    public record DebtReference(String debtRef, Long personAccountId, DebtDirection originDirection,
                                DebtDirection direction, BigDecimal signedOutstanding, int revision) {}

    /**
     * Server-computed effects of a proposed create, correction or reversal; nothing is written. {@code change} is
     * {@code CREATE}, {@code CORRECTION} or {@code REVERSAL}. {@code previousOwnExpenseAmount} is null for a create.
     */
    public record OperationPreview(String change, PersonalOperationKind kind, Integer expectedRevision,
                                   LocalDate transactionDate, BigDecimal paidAmount, BigDecimal ownExpenseAmount,
                                   Long expenseCategoryId, BigDecimal previousOwnExpenseAmount,
                                   List<MoneyEffect> moneyEffects, List<DebtEffect> debtEffects, boolean sufficientFunds) {}

    /** Net change to one money account; {@code sufficient} is false when the write would be rejected for funds. */
    public record MoneyEffect(Long accountId, BigDecimal change, BigDecimal balanceBefore, BigDecimal balanceAfter,
                              boolean sufficient) {}

    /** Change to one debt position; {@code debtRef} and the before amount are null/zero for a debt not yet created. */
    public record DebtEffect(String debtRef, Long personAccountId, BigDecimal change, BigDecimal outstandingBefore,
                             BigDecimal outstandingAfter, DebtDirection directionAfter) {}

    public record RevisionResponse(int revision, String changeKind, String reason, JsonNode before, JsonNode after,
                                   Instant createdAt) {}
}
