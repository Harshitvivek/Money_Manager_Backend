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
import org.hibernate.annotations.Immutable;

/** Immutable snapshot of one expense revision. */
@Entity
@Immutable
@Table(name = "group_expense_revisions")
@Getter @Setter @NoArgsConstructor
public class GroupExpenseRevision {
    public static final String CREATED = "CREATED";
    public static final String CORRECTED = "CORRECTED";
    public static final String REVERSED = "REVERSED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "expense_id", nullable = false, updatable = false)
    private Long expenseId;
    @Column(name = "group_id", nullable = false, updatable = false)
    private Long groupId;
    @Column(nullable = false, updatable = false)
    private long revision;
    @Column(name = "change_kind", nullable = false, updatable = false, length = 10)
    private String changeKind;
    @Column(nullable = false, updatable = false, length = 10)
    private String status;
    @Column(name = "author_membership_id", nullable = false, updatable = false)
    private Long authorMembershipId;
    @Column(name = "actor_membership_id", nullable = false, updatable = false)
    private Long actorMembershipId;
    @Column(nullable = false, updatable = false, precision = 19, scale = 2)
    private BigDecimal amount;
    @Column(name = "transaction_date", nullable = false, updatable = false)
    private LocalDate transactionDate;
    @Column(nullable = false, updatable = false, length = 500)
    private String description;
    @Column(name = "group_category_id", updatable = false)
    private Long groupCategoryId;
    @Column(name = "category_name", updatable = false, length = 100)
    private String categoryName;
    @Column(name = "split_method", updatable = false, length = 10)
    private String splitMethod;
    @Column(name = "expense_kind", nullable = false, updatable = false, length = 10)
    private String expenseKind;
    @Column(name = "business_entity_id", updatable = false)
    private Long businessEntityId;
    @Column(name = "claimant_membership_id", updatable = false)
    private Long claimantMembershipId;
    @Column(updatable = false, length = 500)
    private String reason;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
