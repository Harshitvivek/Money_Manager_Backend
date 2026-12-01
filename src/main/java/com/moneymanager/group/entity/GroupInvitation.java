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
import lombok.Setter;

/** Targeted invitation. The target user ID is server-side only and never returned to clients. */
@Entity
@Table(name = "group_invitations")
@Getter @Setter @NoArgsConstructor
public class GroupInvitation {
    public static final String PENDING = "PENDING";
    public static final String ACCEPTED = "ACCEPTED";
    public static final String DECLINED = "DECLINED";
    public static final String REVOKED = "REVOKED";
    public static final String EXPIRED = "EXPIRED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "group_id", nullable = false, updatable = false)
    private Long groupId;
    @Column(name = "inviter_membership_id", nullable = false, updatable = false)
    private Long inviterMembershipId;
    @Column(name = "target_user_id", nullable = false, updatable = false)
    private Long targetUserId;
    @Column(nullable = false, length = 10)
    private String status;
    @Column(name = "pending_guard")
    private Short pendingGuard;
    @Column(nullable = false)
    private long revision;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;
    @Column(name = "responded_at")
    private Instant respondedAt;

    /** A stored PENDING row past its expiry reads as EXPIRED without being mutated. */
    public String effectiveStatus(Instant now) {
        return PENDING.equals(status) && !now.isBefore(expiresAt) ? EXPIRED : status;
    }

    public void close(String newStatus, Instant now) {
        status = newStatus;
        pendingGuard = null;
        respondedAt = now;
        revision++;
    }
}
