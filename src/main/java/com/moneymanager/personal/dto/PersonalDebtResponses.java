package com.moneymanager.personal.dto;

import com.moneymanager.personal.entity.DebtDirection;
import com.moneymanager.personal.entity.DebtEventKind;
import com.moneymanager.personal.entity.DebtPaymentDirection;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public final class PersonalDebtResponses {
    private PersonalDebtResponses() {
    }

    public enum OriginKind {
        DIRECT, GROUP, LEGACY_LOAN
    }

    /**
     * One owner-only debt position. Positive signed outstanding is a receivable. {@code amount} is the current
     * obligation basis (original loan amount for legacy loans); {@code revision} is the position revision expected by
     * the payment API and is null for legacy loans, which keep using the repayment API.
     */
    public record PersonalDebt(String debtRef, OriginKind originKind, Long operationId, Long transactionId,
                               Long personAccountId, String personAccountName, Long groupId, Long groupPositionId,
                               Integer revision, Integer sourceRevision, DebtDirection direction, BigDecimal amount,
                               BigDecimal signedOutstanding, LocalDate transactionDate) {}

    public record PersonalDebtPage(List<PersonalDebt> items, int page, int size, long totalElements, int totalPages) {}

    public record DebtEvent(DebtEventKind eventKind, BigDecimal signedAmount, int positionRevision,
                            int operationRevision, Long transactionId, Long paymentId, LocalDate effectiveDate,
                            Instant createdAt) {}

    public record PersonalDebtDetail(PersonalDebt debt, List<DebtEvent> history) {}

    public record DebtEventPage(List<DebtEvent> items, int page, int size, long totalElements, int totalPages) {}

    public record DebtPaymentResponse(Long paymentId, String debtRef, Long transactionId, DebtPaymentDirection direction,
                                      BigDecimal amount, Long moneyAccountId, Long personAccountId,
                                      LocalDate transactionDate, String description, int positionRevision,
                                      PersonalDebt debt, Instant createdAt) {}
}
