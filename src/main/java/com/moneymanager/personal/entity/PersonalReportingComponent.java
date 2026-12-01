package com.moneymanager.personal.entity;

import com.moneymanager.category.entity.Category;
import com.moneymanager.transaction.entity.FinancialTransaction;
import com.moneymanager.user.entity.User;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "personal_reporting_components")
@Getter @Setter @NoArgsConstructor
public class PersonalReportingComponent {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "user_id", nullable = false)
    private User user;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "operation_id", nullable = false)
    private PersonalOperation operation;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "transaction_id", nullable = false)
    private FinancialTransaction transaction;
    @Column(nullable = false)
    private int revision;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "category_id", nullable = false)
    private Category category;
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;
    @Column(name = "expense_date", nullable = false)
    private LocalDate expenseDate;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
