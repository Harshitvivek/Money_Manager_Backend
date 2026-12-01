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
import lombok.Setter;import org.hibernate.annotations.Immutable;

/** Immutable receipt of one confirmed settlement. Never contains personal account IDs. */
@Entity
@Immutable
@Table(name = "group_settlement_receipts")
@Getter @Setter @NoArgsConstructor
public class GroupSettlementReceipt {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "group_id", nullable = false, updatable = false)
    private Long groupId;
    @Column(name = "position_id", nullable = false, updatable = false)
    private Long positionId;
    @Column(name = "settlement_id", nullable = false, updatable = false)
    private Long settlementId;
    @Column(name = "business_entity_id", updatable = false)
    private Long businessEntityId;
    @Column(updatable = false, length = 24)
    private String direction;
    @Column(name = "debtor_membership_id", updatable = false)
    private Long debtorMembershipId;
    @Column(name = "creditor_membership_id", updatable = false)
    private Long creditorMembershipId;
    @Column(nullable = false, updatable = false, precision = 19, scale = 2)
    private BigDecimal amount;
    @Column(name = "transaction_date", nullable = false, updatable = false)
    private LocalDate transactionDate;
    /** Position revision produced by this receipt's SETTLEMENT event. */
    @Column(name = "position_revision", nullable = false, updatable = false)
    private long positionRevision;
    @Column(name = "confirmed_by_membership_id", nullable = false, updatable = false)
    private Long confirmedByMembershipId;
    @Column(name = "confirmed_at", nullable = false, updatable = false)
    private Instant confirmedAt;
}