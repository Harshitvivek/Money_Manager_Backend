package com.moneymanager.transaction.entity;

import com.moneymanager.account.entity.Account;
import com.moneymanager.user.entity.User;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "account_entries")
@Getter @Setter @NoArgsConstructor
public class AccountEntry {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "user_id", nullable = false)
    private User user;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "transaction_id", nullable = false)
    private FinancialTransaction transaction;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "account_id", nullable = false)
    private Account account;
    @Column(name = "signed_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal signedAmount;
    @Column(nullable = false)
    private int revision;
    @Enumerated(EnumType.STRING) @Column(name = "entry_kind", nullable = false, length = 30)
    private EntryKind entryKind;
    @Column(name = "effective_date")
    private LocalDate effectiveDate;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}