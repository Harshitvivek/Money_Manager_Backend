package com.moneymanager.personal.entity;

import com.moneymanager.user.entity.User;
import jakarta.persistence.*;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "personal_operation_revisions")
@Getter @Setter @NoArgsConstructor
public class PersonalOperationRevision {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "user_id", nullable = false)
    private User user;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "operation_id", nullable = false)
    private PersonalOperation operation;
    @Column(nullable = false)
    private int revision;
    @Column(name = "change_kind", nullable = false, length = 20)
    private String changeKind;
    @Column(name = "before_snapshot", columnDefinition = "TEXT")
    private String beforeSnapshot;
    @Column(name = "after_snapshot", nullable = false, columnDefinition = "TEXT")
    private String afterSnapshot;
    @Column(length = 500)
    private String reason;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "actor_user_id", nullable = false)
    private User actor;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
