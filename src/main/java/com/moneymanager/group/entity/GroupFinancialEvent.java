package com.moneymanager.group.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.Immutable;

/** Append-only directed obligation: the debtor owes the creditor {@code amount} more, with its source provenance. */
@Entity
@Immutable
@Table(name = "group_financial_events")
@Getter @Setter @NoArgsConstructor
public class GroupFinancialEvent {
    public static final String EXPENSE_SHARE = "EXPENSE_SHARE";
    public static final String BUSINESS_CLAIM = "BUSINESS_CLAIM";
    /** Correction/reversal difference on a shared pair; the direction follows the sign of the difference. */
    public static final String SHARE_ADJUSTMENT = "SHARE_ADJUSTMENT";
    /** Correction/reversal difference on a business claim; the employee owes the business when it is negative. */
    public static final String CLAIM_ADJUSTMENT = "CLAIM_ADJUSTMENT";
    /** Confirmed settlement receipt: inverse of the paid debt direction, no expense source (Chunk 14). */
    public static final String SETTLEMENT = "SETTLEMENT";
    /** Confirmed compensation of a receipt: same direction as the originally paid debt, no expense source. */
    public static final String COMPENSATION = "COMPENSATION";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "group_id", nullable = false, updatable = false)
    private Long groupId;
    @Column(name = "position_id", nullable = false, updatable = false)
    private Long positionId;
    @Column(name = "position_revision", nullable = false, updatable = false)
    private long positionRevision;
    @Column(name = "event_type", nullable = false, updatable = false, length = 20)
    private String eventType;
    /** Null for SETTLEMENT and COMPENSATION events. */
    @Column(name = "expense_id", updatable = false)
    private Long expenseId;
    @Column(name = "expense_revision", updatable = false)
    private Long expenseRevision;
    @Column(name = "settlement_receipt_id", updatable = false)
    private Long settlementReceiptId;
    @Column(name = "settlement_compensation_id", updatable = false)
    private Long settlementCompensationId;
    @Column(name = "allocation_id", updatable = false)
    private Long allocationId;
    /** Null when the business entity is the debtor. */
    @Column(name = "debtor_membership_id", updatable = false)
    private Long debtorMembershipId;
    /** Null when the business entity is the creditor. */
    @Column(name = "creditor_membership_id", updatable = false)
    private Long creditorMembershipId;
    @Column(name = "business_entity_id", updatable = false)
    private Long businessEntityId;
    @Column(nullable = false, updatable = false, precision = 19, scale = 2)
    private BigDecimal amount;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
