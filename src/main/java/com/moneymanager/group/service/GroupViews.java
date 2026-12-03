package com.moneymanager.group.service;

import com.moneymanager.group.dto.GroupDtos.ActivityResponse;
import com.moneymanager.group.dto.GroupDtos.CategoryResponse;
import com.moneymanager.group.dto.GroupDtos.GroupResponse;
import com.moneymanager.group.dto.GroupDtos.InvitationResponse;
import com.moneymanager.group.dto.GroupDtos.InviteLinkResponse;
import com.moneymanager.group.dto.GroupDtos.MembershipResponse;
import com.moneymanager.group.dto.GroupDtos.PersonRef;
import com.moneymanager.group.entity.ExpenseGroup;
import com.moneymanager.group.entity.GroupAuditEvent;
import com.moneymanager.group.entity.GroupCategory;
import com.moneymanager.group.entity.GroupInvitation;
import com.moneymanager.group.entity.GroupInviteLink;
import com.moneymanager.group.entity.GroupMembership;
import com.moneymanager.group.repository.GroupAuditEventRepository;
import com.moneymanager.group.repository.GroupMembershipRepository;
import com.moneymanager.user.entity.GroupIdentity;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.GroupIdentityRepository;
import com.moneymanager.user.repository.UserRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** Maps group entities to responses that expose only username and display name for people. */
@Component
public class GroupViews {
    private final GroupIdentityRepository identities;
    private final UserRepository users;
    private final GroupMembershipRepository memberships;
    private final GroupAuditEventRepository audit;

    public GroupViews(GroupIdentityRepository identities, UserRepository users, GroupMembershipRepository memberships,
                      GroupAuditEventRepository audit) {
        this.identities = identities;
        this.users = users;
        this.memberships = memberships;
        this.audit = audit;
    }

    public static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    /** Batch-resolved public identity of users. */
    public final class People {
        private final Map<Long, PersonRef> byUser = new HashMap<>();

        People(Collection<Long> userIds) {
            List<Long> ids = userIds.stream().filter(Objects::nonNull).distinct().toList();
            if (ids.isEmpty()) return;
            Map<Long, String> names = users.findAllById(ids).stream()
                    .collect(Collectors.toMap(User::getId, user -> user.getDisplayName() == null ? "" : user.getDisplayName()));
            for (GroupIdentity identity : identities.findByUserIdIn(ids)) {
                String display = names.getOrDefault(identity.getUserId(), "");
                byUser.put(identity.getUserId(), new PersonRef(identity.getUsername(), display.isEmpty() ? null : display));
            }
        }

        public PersonRef of(Long userId) {
            return userId == null ? null : byUser.get(userId);
        }
    }

    public People people(Collection<Long> userIds) {
        return new People(userIds);
    }

    public MembershipResponse membership(GroupMembership membership, People people) {
        if (membership == null) return null;
        PersonRef person = people.of(membership.getUserId());
        String exitReason = switch (membership.getStatus()) {
            case GroupMembership.LEFT -> "VOLUNTARY";
            case GroupMembership.REMOVED -> "ADMIN_DEACTIVATED";
            default -> null;
        };
        return new MembershipResponse(membership.getId(), person == null ? null : person.username(),
                person == null ? null : person.displayName(), membership.getRole(), membership.getStatus(), exitReason,
                membership.getRevision(), membership.getFirstJoinedAt(), membership.getJoinedAt(), membership.getLeftAt());
    }

    public MembershipResponse membership(GroupMembership membership) {
        return membership(membership, people(List.of(membership.getUserId())));
    }

    public GroupResponse group(ExpenseGroup group, GroupMembership mine) {
        return group(group, mine, people(mine == null ? List.of() : List.of(mine.getUserId())));
    }

    public GroupResponse group(ExpenseGroup group, GroupMembership mine, People people) {
        return new GroupResponse(group.getId(), group.getName(), group.getDescription(), group.getGroupType(),
                group.getCurrency(), group.getStatus(), group.getRevision(), membership(mine, people),
                group.getCreatedAt(), group.getUpdatedAt(), group.getArchivedAt());
    }

    public CategoryResponse category(GroupCategory category) {
        return new CategoryResponse(category.getId(), category.getGroupId(), category.getName(), category.getStatus(),
                category.getRevision(), category.getCreatedAt(), category.getUpdatedAt());
    }

    public InviteLinkResponse link(GroupInviteLink link, Instant now) {
        return new InviteLinkResponse(link.getId(), link.getGroupId(), link.getCreatorMembershipId(),
                link.getClientRequestId(), link.effectiveStatus(now), link.getRevision(), link.getCreatedAt(),
                link.getExpiresAt(), link.getRevokedAt());
    }

    public List<InvitationResponse> invitations(List<GroupInvitation> invitations,
                                                Function<Long, ExpenseGroup> groupsById, Instant now) {
        Map<Long, Long> inviterUsers = new HashMap<>();
        memberships.findAllById(invitations.stream().map(GroupInvitation::getInviterMembershipId).distinct().toList())
                .forEach(m -> inviterUsers.put(m.getId(), m.getUserId()));
        People people = people(java.util.stream.Stream.concat(inviterUsers.values().stream(),
                invitations.stream().map(GroupInvitation::getTargetUserId)).toList());
        return invitations.stream().map(invitation -> {
            ExpenseGroup group = groupsById.apply(invitation.getGroupId());
            return new InvitationResponse(invitation.getId(), invitation.getGroupId(), group.getName(),
                    group.getGroupType(), people.of(inviterUsers.get(invitation.getInviterMembershipId())),
                    people.of(invitation.getTargetUserId()), invitation.effectiveStatus(now), invitation.getRevision(),
                    invitation.getCreatedAt(), invitation.getExpiresAt(), invitation.getRespondedAt());
        }).toList();
    }

    public InvitationResponse invitation(GroupInvitation invitation, ExpenseGroup group, Instant now) {
        return invitations(List.of(invitation), id -> group, now).get(0);
    }

    public List<ActivityResponse> activity(List<GroupAuditEvent> events) {
        Map<Long, Long> subjectUsers = new HashMap<>();
        memberships.findAllById(events.stream().map(GroupAuditEvent::getSubjectMembershipId).filter(Objects::nonNull)
                .distinct().toList()).forEach(m -> subjectUsers.put(m.getId(), m.getUserId()));
        People people = people(java.util.stream.Stream.concat(subjectUsers.values().stream(),
                events.stream().map(GroupAuditEvent::getActorUserId)).toList());
        return events.stream().map(event -> new ActivityResponse(event.getId(), event.getEventType(),
                people.of(event.getActorUserId()), event.getSubjectMembershipId(),
                people.of(subjectUsers.get(event.getSubjectMembershipId())), event.getInvitationId(),
                event.getInviteLinkId(), event.getCategoryId(), event.getPreviousRole(), event.getNewRole(),
                event.getPreviousStatus(), event.getNewStatus(), event.getGroupRevision(), event.getCreatedAt())).toList();
    }

    /** Fluent builder for one append-only audit row. */
    public final class Audit {
        private final GroupAuditEvent event = new GroupAuditEvent();

        private Audit(ExpenseGroup group, String type, Long actorUserId, Instant at) {
            event.setGroupId(group.getId());
            event.setEventType(type);
            event.setActorUserId(actorUserId);
            event.setGroupRevision(group.getRevision());
            event.setCreatedAt(at);
        }

        public Audit subject(GroupMembership membership) {
            event.setSubjectMembershipId(membership.getId());
            return this;
        }

        public Audit roles(String previous, String next) {
            event.setPreviousRole(previous);
            event.setNewRole(next);
            return this;
        }

        public Audit statuses(String previous, String next) {
            event.setPreviousStatus(previous);
            event.setNewStatus(next);
            return this;
        }

        public Audit invitation(GroupInvitation invitation) {
            event.setInvitationId(invitation.getId());
            return this;
        }

        public Audit link(GroupInviteLink link) {
            event.setInviteLinkId(link.getId());
            return this;
        }

        public Audit category(GroupCategory category) {
            event.setCategoryId(category.getId());
            return this;
        }

        public void append() {
            audit.save(event);
        }
    }

    /** Records the group's current revision, so call after advancing it. */
    public Audit audit(ExpenseGroup group, String type, Long actorUserId, Instant at) {
        return new Audit(group, type, actorUserId, at);
    }
}
