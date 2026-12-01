package com.moneymanager.personal.entity;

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
@Table(name = "personal_debt_events")
@Getter @Setter @NoArgsConstructor
public class PersonalDebtEvent {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "user_id", nullable = false)
    private User user;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "origin_id", nullable = false)
    private PersonalDebtOrigin origin;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "operation_id", nullable = false)
    private PersonalOperation operation;
    @Column(name = "operation_revision", nullable = false)
    private int operationRevision;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "transaction_id", nullable = false)
    private FinancialTransaction transaction;
    @Enumerated(EnumType.STRING) @Column(name = "event_kind", nullable = false, length = 30)
    private DebtEventKind eventKind;
    @Column(name = "signed_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal signedAmount;
    @Column(name = "position_revision", nullable = false)
    private int positionRevision;
    @Column(name = "effective_date", nullable = false)
    private LocalDate effectiveDate;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
