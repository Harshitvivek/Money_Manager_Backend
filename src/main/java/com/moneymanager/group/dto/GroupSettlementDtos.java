package com.moneymanager.group.dto;

import com.moneymanager.group.dto.GroupExpenseDtos.PositionParty;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Group settlement contracts (Chunk 14). Debtor is the party who paid, creditor the party who received; the business
 * side of a business settlement is a {@code BUSINESS} {@link PositionParty}, never a member. No DTO here carries a
 * personal account ID.
 */
public final class GroupSettlementDtos {
    private GroupSettlementDtos() {}

    /** {@code representedParty} is {@code MEMBER} (acting for themself) or {@code BUSINESS} (owner/admin for it). */
    public record Proposer(Long membershipId, String representedParty) {}

    /** Append-only state change; {@code actorMembershipId} is null for system invalidations. */
    public record Transition(Long id, String fromState, String toState, long revision, Long actorMembershipId,
                             String cause, Instant createdAt) {}

    /**
     * {@code SETTLED_LOT}: the oldest-first part of an open lot paid by this receipt (lot = {@code sourceEventId}).
     * {@code NETTING_OFFSET}: an opposite-direction source event that had already reduced lot {@code lotEventId}.
     * {@code expenseId}/{@code expenseRevision} are null when the source is a compensation event.
     */
    public record ReceiptAllocation(int line, String kind, Long sourceEventId, String sourceEventType, Long lotEventId,
                                    Long expenseId, Long expenseRevision, BigDecimal amount) {}

    /** Immutable receipt of a confirmed settlement; {@code positionRevision} is the revision its event produced. */
    public record Receipt(Long id, Long groupId, Long positionId, Long settlementId, String direction,
                          PositionParty debtor, PositionParty creditor, BigDecimal amount, LocalDate transactionDate,
                          long positionRevision, Long confirmedByMembershipId, Instant confirmedAt,
                          List<ReceiptAllocation> allocations) {}

    /** Mutable compensation head of a receipt, reported separately from the immutable receipt. */
    public record CompensationHead(long revision, BigDecimal compensatedAmount, BigDecimal uncompensatedAmount) {}

    public record Compensation(Long id, Long groupId, Long positionId, Long settlementId, Long originalReceiptId,
                               long revision, long receiptRevision, long positionRevision, String state,
                               String direction, Proposer proposer, PositionParty debtor, PositionParty creditor,
                               BigDecimal amount, LocalDate transactionDate, String reason,
                               Long respondedByMembershipId, Instant respondedAt, String invalidationCause,
                               Long confirmedPositionRevision, Instant createdAt, Instant updatedAt,
                               List<Transition> history) {}

    /** List item: no allocations, compensations or history. */
    public record SettlementSummary(Long id, Long groupId, Long positionId, String positionKind, long revision,
                                    long positionRevision, String state, String direction, Proposer proposer,
                                    PositionParty debtor, PositionParty creditor, BigDecimal amount,
                                    LocalDate transactionDate, String description, Long respondedByMembershipId,
                                    Instant respondedAt, String invalidationCause, Long receiptId,
                                    CompensationHead compensationHead, Instant createdAt, Instant updatedAt) {}

    /** Detail: the receipt and compensation head exist only once confirmed. */
    public record Settlement(Long id, Long groupId, Long positionId, String positionKind, long revision,
                             long positionRevision, String state, String direction, Proposer proposer,
                             PositionParty debtor, PositionParty creditor, BigDecimal amount, LocalDate transactionDate,
                             String description, Long respondedByMembershipId, Instant respondedAt,
                             String invalidationCause, Receipt receipt, CompensationHead compensationHead,
                             List<Compensation> compensations, List<Transition> history, Instant createdAt,
                             Instant updatedAt) {}
}
