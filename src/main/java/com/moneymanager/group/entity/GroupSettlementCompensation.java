package com.moneymanager.group.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * A two-party proposal to undo part of a confirmed settlement receipt. Parties are the receipt's parties (the debtor
 * paid the creditor). Its basis is the receipt's compensation head revision, not the position revision; confirmation
 * appends one COMPENSATION event in the original debt direction and never edits the receipt.
 */
@Entity
@Table(name = "group_settlement_compensations")
@Getter @Setter @NoArgsConstructor
public class GroupSettlementCompensation {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "group_id", nullable = false, updatable = false)
    private Long groupId;
    @Column(name = "position_id", nullable = false, updatable = false)
    private Long positionId;
    @Column(name = "original_receipt_id", nullable = false, updatable = false)
    private Long originalReceiptId;
    /** The compensation head revision this proposal was made against. */
    @Column(name = "receipt_revision", nullable = false, updatable = false)
    private long receiptRevision;
    @Column(nullable = false)
    private long revision;
    @Column(nullable = false, length = 12)
    private String state;
    /** Informational: the position revision when proposed. Compensations are not invalidated by position changes. */
    @Column(name = "position_revision", nullable = false, updatable = false)
    private long positionRevision;
    @Column(name = "business_entity_id", updatable = false)
    private Long businessEntityId;
    @Column(updatable = false, length = 24)
    private String direction;
    @Column(name = "debtor_membership_id", updatable = false)
    private Long debtorMembershipId;
    @Column(name = "creditor_membership_id", updatable = false)
    private Long creditorMembershipId;
    @Column(name = "proposer_membership_id", nullable = false, updatable = false)
    private Long proposerMembershipId;
    @Column(name = "represented_party", nullable = false, updatable = false, length = 10)
    private String representedParty;
    @Column(nullable = false, updatable = false, precision = 19, scale = 2)
    private BigDecimal amount;
    @Column(name = "transaction_date", nullable = false, updatable = false)
    private LocalDate transactionDate;
    @Column(nullable = false, updatable = false, length = 500)
    private String reason;
    @Column(name = "responded_by_membership_id")
    private Long respondedByMembershipId;
    @Column(name = "responded_at")
    private Instant respondedAt;
    @Column(name = "invalidation_cause", length = 24)
    private String invalidationCause;
    /** Position revision produced by the COMPENSATION event; set only when confirmed. */
    @Column(name = "confirmed_position_revision")
    private Long confirmedPositionRevision;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public boolean isPending() {
        return GroupSettlement.PENDING.equals(state);
    }
}