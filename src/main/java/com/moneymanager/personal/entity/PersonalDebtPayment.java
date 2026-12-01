package com.moneymanager.personal.entity;

import com.moneymanager.account.entity.Account;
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
@Table(name = "personal_debt_payments")
@Getter @Setter @NoArgsConstructor
public class PersonalDebtPayment {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "user_id", nullable = false)
    private User user;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "origin_id", nullable = false)
    private PersonalDebtOrigin origin;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "event_id", nullable = false)
    private PersonalDebtEvent event;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "transaction_id", nullable = false)
    private FinancialTransaction transaction;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "money_account_id", nullable = false)
    private Account moneyAccount;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 20)
    private DebtPaymentDirection direction;
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;
    @Column(name = "transaction_date", nullable = false)
    private LocalDate transactionDate;
    @Column(length = 500)
    private String description;
    @Column(name = "position_revision", nullable = false)
    private int positionRevision;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
