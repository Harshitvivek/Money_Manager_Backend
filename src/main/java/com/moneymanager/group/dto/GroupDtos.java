package com.moneymanager.group.dto;

import java.time.Instant;
import java.util.List;
import java.util.function.Function;
import org.springframework.data.domain.Page;

/**
 * Group responses expose only group data and minimal public identity (username and display name). Numeric user IDs,
 * mobile numbers, user codes, accounts, balances and invite-link secrets (except once, on creation) are never returned.
 */
public final class GroupDtos {
    private GroupDtos() {}

    public record PersonRef(String username, String displayName) {}

    /** {@code exitReason} is {@code VOLUNTARY} for LEFT, {@code ADMIN_DEACTIVATED} for REMOVED, null while active. */
    public record MembershipResponse(Long id, String username, String displayName, String role, String status,
                                     String exitReason, long revision, Instant firstJoinedAt, Instant joinedAt,
                                     Instant leftAt) {}

    public record GroupResponse(Long id, String name, String description, String type, String currency, String status,
                                long revision, MembershipResponse myMembership, Instant createdAt, Instant updatedAt,
                                Instant archivedAt) {}

    /** Result of a membership change: the group at its new revision and the affected membership. */
    public record MembershipChange(GroupResponse group, MembershipResponse membership) {}

    public record CategoryResponse(Long id, Long groupId, String name, String status, long revision,
                                   Instant createdAt, Instant updatedAt) {}

    public record CategoryChange(CategoryResponse category, long groupRevision) {}

    public record InvitationResponse(Long id, Long groupId, String groupName, String groupType, PersonRef inviter,
                                     PersonRef target, String status, long revision, Instant createdAt,
                                     Instant expiresAt, Instant respondedAt) {}

    public record InvitationChange(InvitationResponse invitation, long groupRevision) {}

    /** Accepting an invitation or link returns the caller's group view; {@code joined} is false when already active. */
    public record JoinResponse(GroupResponse group, boolean joined) {}

    public record InviteLinkResponse(Long id, Long groupId, Long creatorMembershipId, String clientRequestId,
                                     String status, long revision, Instant createdAt, Instant expiresAt,
                                     Instant revokedAt) {}

    public record InviteLinkChange(InviteLinkResponse link, long groupRevision) {}

    /** The only response that ever carries the plaintext link code. It is never stored or replayed. */
    public record CreatedInviteLink(InviteLinkResponse link, String code, long groupRevision) {}

    /** Pre-join preview: no members, history, revision or IDs beyond what the caller already holds. */
    public record InviteLinkPreview(String groupName, String groupType, Instant expiresAt, String myMembershipStatus) {}

    public record ActivityResponse(Long id, String type, PersonRef actor, Long subjectMembershipId, PersonRef subject,
                                   Long invitationId, Long inviteLinkId, Long categoryId, String previousRole,
                                   String newRole, String previousStatus, String newStatus, long groupRevision,
                                   Instant createdAt) {}

    public record PageResponse<T>(List<T> items, int page, int size, long totalElements, int totalPages) {
        public static <E, T> PageResponse<T> of(Page<E> page, Function<E, T> mapper) {
            return new PageResponse<>(page.getContent().stream().map(mapper).toList(), page.getNumber(), page.getSize(),
                    page.getTotalElements(), page.getTotalPages());
        }

        public static <T> PageResponse<T> of(Page<?> page, List<T> items) {
            return new PageResponse<>(items, page.getNumber(), page.getSize(), page.getTotalElements(),
                    page.getTotalPages());
        }
    }
}
