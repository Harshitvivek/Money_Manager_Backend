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
 * A two-party settlement proposal on one position. It records that an external payment happened; it moves no money
 * and changes no balance until the counterpart confirms it. The debtor is the party who paid, the creditor the party
 * who received; in a business group the business entity is one side (NULL member) and {@code direction} says who paid.
 */
@Entity
@Table(name = "group_settlements")
@Getter @Setter @NoArgsConstructor
public class GroupSettlement {
    public static final String PENDING = "PENDING";
    public static final String CONFIRMED = "CONFIRMED";
    public static final String REJECTED = "REJECTED";
    public static final String CANCELLED = "CANCELLED";
    public static final String INVALIDATED = "INVALIDATED";
    public static final String BUSINESS_TO_EMPLOYEE = "BUSINESS_TO_EMPLOYEE";
    public static final String EMPLOYEE_TO_BUSINESS = "EMPLOYEE_TO_BUSINESS";
    public static final String MEMBER = "MEMBER";
    public static final String BUSINESS = "BUSINESS";
    public static final String EXPENSE_CHANGED = "EXPENSE_CHANGED";
    public static final String SETTLEMENT_CONFIRMED = "SETTLEMENT_CONFIRMED";
    public static final String COMPENSATION_CONFIRMED = "COMPENSATION_CONFIRMED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "group_id", nullable = false, updatable = false)
    private Long groupId;
    @Column(name = "position_id", nullable = false, updatable = false)
    private Long positionId;
    @Column(nullable = false)
    private long revision;
    @Column(nullable = false, length = 12)
    private String state;
    /** The position revision the proposal was made against; any later position change makes it stale. */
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
    @Column(updatable = false, length = 500)
    private String description;
    @Column(name = "responded_by_membership_id")
    private Long respondedByMembershipId;
    @Column(name = "responded_at")
    private Instant respondedAt;
    @Column(name = "invalidation_cause", length = 24)
    private String invalidationCause;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public boolean isPending() {
        return PENDING.equals(state);
    }
}