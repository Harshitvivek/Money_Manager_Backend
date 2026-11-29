package com.moneymanager.repayment.entity;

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
@Table(name = "repayments")
@Getter @Setter @NoArgsConstructor
public class Repayment {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "user_id", nullable = false)
    private User user;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "original_transaction_id", nullable = false)
    private FinancialTransaction originalTransaction;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "repayment_transaction_id", nullable = false)
    private FinancialTransaction repaymentTransaction;
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;
    @Column(name = "transaction_date", nullable = false)
    private LocalDate transactionDate;
    @Column(length = 500)
    private String description;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}