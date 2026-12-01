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

/** Expense head mirroring its latest revision; the immutable history lives in {@link GroupExpenseRevision}. */
@Entity
@Table(name = "group_expenses")
@Getter @Setter @NoArgsConstructor
public class GroupExpense {
    public static final String POSTED = "POSTED";
    public static final String REVERSED = "REVERSED";
    public static final String SHARED = "SHARED";
    public static final String BUSINESS = "BUSINESS";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "group_id", nullable = false, updatable = false)
    private Long groupId;
    @Column(name = "author_membership_id", nullable = false, updatable = false)
    private Long authorMembershipId;
    @Column(nullable = false, length = 10)
    private String status;
    @Column(nullable = false)
    private long revision;
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;
    @Column(name = "transaction_date", nullable = false)
    private LocalDate transactionDate;
    @Column(nullable = false, length = 500)
    private String description;
    @Column(name = "group_category_id")
    private Long groupCategoryId;
    /** Null for business expenses. */
    @Column(name = "split_method", length = 10)
    private String splitMethod;
    @Column(name = "expense_kind", nullable = false, updatable = false, length = 10)
    private String expenseKind;
    @Column(name = "business_entity_id", updatable = false)
    private Long businessEntityId;
    @Column(name = "claimant_membership_id", updatable = false)
    private Long claimantMembershipId;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
