package com.moneymanager.transaction.entity;

import com.moneymanager.user.entity.User;
import jakarta.persistence.*;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "transaction_revisions")
@Getter @Setter @NoArgsConstructor
public class TransactionRevision {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "user_id", nullable = false)
    private User user;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "transaction_id", nullable = false)
    private FinancialTransaction transaction;
    @Column(nullable = false)
    private int revision;
    @Column(nullable = false, columnDefinition = "TEXT")
    private String snapshot;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}