package com.moneymanager.personal.entity;

import com.moneymanager.account.entity.Account;
import com.moneymanager.user.entity.User;
import jakarta.persistence.*;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "personal_debt_origins")
@Getter @Setter @NoArgsConstructor
public class PersonalDebtOrigin {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "user_id", nullable = false)
    private User user;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "operation_id", nullable = false)
    private PersonalOperation operation;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "person_account_id", nullable = false)
    private Account personAccount;
    @Enumerated(EnumType.STRING) @Column(name = "origin_direction", nullable = false, length = 20)
    private DebtDirection originDirection;
    @Column(name = "position_revision", nullable = false)
    private int positionRevision;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
