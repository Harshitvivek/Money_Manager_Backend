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
import org.hibernate.annotations.Immutable;

/** Append-only lifecycle audit row. */
@Entity
@Immutable
@Table(name = "group_audit_events")
@Getter @Setter @NoArgsConstructor
public class GroupAuditEvent {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "group_id", nullable = false)
    private Long groupId;
    @Column(name = "event_type", nullable = false, length = 30)
    private String eventType;
    @Column(name = "actor_user_id", nullable = false)
    private Long actorUserId;
    @Column(name = "subject_membership_id")
    private Long subjectMembershipId;
    @Column(name = "invitation_id")
    private Long invitationId;
    @Column(name = "invite_link_id")
    private Long inviteLinkId;
    @Column(name = "category_id")
    private Long categoryId;
    @Column(name = "previous_role", length = 10)
    private String previousRole;
    @Column(name = "new_role", length = 10)
    private String newRole;
    @Column(name = "previous_status", length = 10)
    private String previousStatus;
    @Column(name = "new_status", length = 10)
    private String newStatus;
    @Column(name = "group_revision", nullable = false)
    private long groupRevision;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
