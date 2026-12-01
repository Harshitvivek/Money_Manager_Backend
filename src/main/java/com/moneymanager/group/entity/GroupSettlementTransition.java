package com.moneymanager.group.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;import org.hibernate.annotations.Immutable;

/** Append-only audit of a settlement or compensation state change. The actor is null only for invalidations. */
@Entity
@Immutable
@Table(name = "group_settlement_transitions")
@Getter @Setter @NoArgsConstructor
public class GroupSettlementTransition {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "group_id", nullable = false, updatable = false)
    private Long groupId;
    @Column(name = "settlement_id", updatable = false)
    private Long settlementId;
    @Column(name = "compensation_id", updatable = false)
    private Long compensationId;
    @Column(name = "from_state", updatable = false, length = 12)
    private String fromState;
    @Column(name = "to_state", nullable = false, updatable = false, length = 12)
    private String toState;
    @Column(nullable = false, updatable = false)
    private long revision;
    @Column(name = "actor_membership_id", updatable = false)
    private Long actorMembershipId;
    @Column(updatable = false, length = 24)
    private String cause;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}