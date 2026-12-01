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

/** Stable membership head: one row per (group, user), reused on rejoin/readmission and never deleted. */
@Entity
@Table(name = "group_memberships")
@Getter @Setter @NoArgsConstructor
public class GroupMembership {
    public static final String OWNER = "OWNER";
    public static final String ADMIN = "ADMIN";
    public static final String MEMBER = "MEMBER";
    public static final String ACTIVE = "ACTIVE";
    public static final String LEFT = "LEFT";
    public static final String REMOVED = "REMOVED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "group_id", nullable = false, updatable = false)
    private Long groupId;
    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;
    @Column(nullable = false, length = 10)
    private String role;
    @Column(nullable = false, length = 10)
    private String status;
    @Column(name = "owner_guard")
    private Short ownerGuard;
    @Column(nullable = false)
    private long revision;
    @Column(name = "first_joined_at", nullable = false, updatable = false)
    private Instant firstJoinedAt;
    @Column(name = "joined_at", nullable = false)
    private Instant joinedAt;
    @Column(name = "left_at")
    private Instant leftAt;

    public boolean isActive() {
        return ACTIVE.equals(status);
    }

    public boolean isOwner() {
        return isActive() && OWNER.equals(role);
    }

    public boolean isManager() {
        return isActive() && (OWNER.equals(role) || ADMIN.equals(role));
    }

    /** Keeps the DB owner guard consistent with the role. */
    public void assignRole(String newRole) {
        role = newRole;
        ownerGuard = OWNER.equals(newRole) ? Short.valueOf((short) 1) : null;
    }
}
