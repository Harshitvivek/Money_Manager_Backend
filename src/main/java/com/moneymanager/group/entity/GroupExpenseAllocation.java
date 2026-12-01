package com.moneymanager.group.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.Immutable;

/** Exact awarded share of one participant in one expense revision. */
@Entity
@Immutable
@Table(name = "group_expense_allocations")
@Getter @Setter @NoArgsConstructor
public class GroupExpenseAllocation {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "expense_id", nullable = false, updatable = false)
    private Long expenseId;
    @Column(name = "group_id", nullable = false, updatable = false)
    private Long groupId;
    @Column(nullable = false, updatable = false)
    private long revision;
    @Column(name = "membership_id", nullable = false, updatable = false)
    private Long membershipId;
    @Column(nullable = false, updatable = false, precision = 19, scale = 2)
    private BigDecimal amount;
    @Column(updatable = false, precision = 7, scale = 4)
    private BigDecimal percentage;
}
