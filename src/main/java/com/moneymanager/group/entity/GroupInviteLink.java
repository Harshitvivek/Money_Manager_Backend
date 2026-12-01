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

/** Reusable group invite link. Only the SHA-256 hash of its random code is persisted. */
@Entity
@Table(name = "group_invite_links")
@Getter @Setter @NoArgsConstructor
public class GroupInviteLink {
    public static final String ACTIVE = "ACTIVE";
    public static final String REVOKED = "REVOKED";
    public static final String EXPIRED = "EXPIRED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "group_id", nullable = false, updatable = false)
    private Long groupId;
    @Column(name = "creator_membership_id", nullable = false, updatable = false)
    private Long creatorMembershipId;
    @Column(name = "client_request_id", nullable = false, length = 36, updatable = false, columnDefinition = "char(36)")
    private String clientRequestId;
    @Column(name = "code_hash", nullable = false, length = 64, updatable = false, columnDefinition = "char(64)")
    private String codeHash;
    @Column(nullable = false, length = 10)
    private String status;
    @Column(nullable = false)
    private long revision;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;
    @Column(name = "revoked_at")
    private Instant revokedAt;

    public String effectiveStatus(Instant now) {
        return ACTIVE.equals(status) && !now.isBefore(expiresAt) ? EXPIRED : status;
    }
}
