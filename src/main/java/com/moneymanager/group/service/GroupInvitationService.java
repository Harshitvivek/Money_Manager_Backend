package com.moneymanager.group.service;

import static com.moneymanager.group.service.GroupAccess.requireActiveGroup;
import static com.moneymanager.group.service.GroupAccess.requireManager;
import static com.moneymanager.group.service.GroupAccess.requireRevision;

import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.group.dto.GroupDtos.CreatedInviteLink;
import com.moneymanager.group.dto.GroupDtos.InvitationChange;
import com.moneymanager.group.dto.GroupDtos.InvitationResponse;
import com.moneymanager.group.dto.GroupDtos.InviteLinkChange;
import com.moneymanager.group.dto.GroupDtos.InviteLinkPreview;
import com.moneymanager.group.dto.GroupDtos.InviteLinkResponse;
import com.moneymanager.group.dto.GroupDtos.JoinResponse;
import com.moneymanager.group.dto.GroupDtos.PageResponse;
import com.moneymanager.group.dto.StrictBody;
import com.moneymanager.group.entity.ExpenseGroup;
import com.moneymanager.group.entity.GroupInvitation;
import com.moneymanager.group.entity.GroupInviteLink;
import com.moneymanager.group.entity.GroupMembership;
import com.moneymanager.group.repository.ExpenseGroupRepository;
import com.moneymanager.group.repository.GroupInvitationRepository;
import com.moneymanager.group.repository.GroupInviteLinkRepository;
import com.moneymanager.group.repository.GroupMembershipRepository;
import com.moneymanager.group.service.GroupAccess.Access;
import com.moneymanager.group.service.GroupAccess.Locked;
import com.moneymanager.transaction.service.FinancialIdempotencyStore;
import com.moneymanager.transaction.service.FinancialIdempotencyStore.StoredResponse;
import com.moneymanager.user.entity.GroupIdentity;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.GroupIdentityRepository;
import com.moneymanager.user.service.GroupIdentityRateLimiter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * Targeted invitations and reusable invite links. Accepting either is explicit membership consent by the
 * authenticated, activated user; nobody is ever added silently. Link codes are 256-bit random values returned once;
 * only their SHA-256 hash is stored, and they never appear in logs, idempotency records or audit rows.
 */
@Service
public class GroupInvitationService {
    public static final String INVITE_OPERATION = "GROUP_INVITATION_CREATE";
    private static final String INVITE_SCHEMA = "group.invitation.create.v1";
    public static final Duration INVITATION_TTL = Duration.ofHours(168);
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]{2,29}");
    private static final Pattern USER_CODE = Pattern.compile("U[0-9A-HJKMNP-TV-Z]{26}");
    private static final Pattern GROUP_USER_REF = Pattern.compile("gu_[0-9A-HJKMNP-TV-Z]{26}");
    private static final Pattern LINK_CODE = Pattern.compile("G-[A-Za-z0-9_-]{43}");
    private static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private final GroupAccess access;
    private final GroupViews views;
    private final ExpenseGroupRepository groups;
    private final GroupMembershipRepository memberships;
    private final GroupInvitationRepository invitations;
    private final GroupInviteLinkRepository links;
    private final GroupIdentityRepository identities;
    private final GroupIdentityRateLimiter limiter;
    private final FinancialIdempotencyStore idempotency;
    private final SecureRandom random = new SecureRandom();

    public GroupInvitationService(GroupAccess access, GroupViews views, ExpenseGroupRepository groups,
                                  GroupMembershipRepository memberships, GroupInvitationRepository invitations,
                                  GroupInviteLinkRepository links, GroupIdentityRepository identities,
                                  GroupIdentityRateLimiter limiter, FinancialIdempotencyStore idempotency) {
        this.access = access;
        this.views = views;
        this.groups = groups;
        this.memberships = memberships;
        this.invitations = invitations;
        this.links = links;
        this.identities = identities;
        this.limiter = limiter;
        this.idempotency = idempotency;
    }

    // ---------------------------------------------------------------- targeted invitations

    /**
     * Owner/admin invites an activated user by exact {@code GROUP_USER_REF}, {@code USERNAME} or {@code USER_CODE}.
     * Every target resolution counts against the lookup rate limit, and every miss is the same not-found error.
     */
    public StoredResponse invite(Long userId, String key, Long groupId, JsonNode json) {
        access.requireEnabled();
        FinancialIdempotencyStore.validateKey(key);
        StrictBody body = StrictBody.of(json, "expectedGroupRevision", "target");
        Long groupRevision = body.revision("expectedGroupRevision");
        StrictBody target = body.object("target", "kind", "value");
        String kind = target == null ? null : target.text("kind", true);
        String value = target == null ? null : target.text("value", true);
        if (kind != null && !Set.of("GROUP_USER_REF", "USERNAME", "USER_CODE").contains(kind))
            body.reject("target.kind", "Kind must be GROUP_USER_REF, USERNAME or USER_CODE");
        body.throwIfInvalid();
        access.requireIdentity(userId);
        Access pre = access.access(groupId, userId);
        limiter.consume(userId, GroupIdentityRateLimiter.Scope.LOOKUP);
        String normalized = "USERNAME".equals(kind) ? value.toLowerCase(Locale.ROOT) : value;
        GroupIdentity invitee = resolveTarget(kind, value).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, ErrorCode.GROUP_USER_NOT_FOUND, "Group user not found"));
        String fingerprint = idempotency.fingerprint(
                new InvitePayload(INVITE_SCHEMA, groupId, groupRevision, kind, normalized));
        Long inviteeId = invitee.getUserId();
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of(inviteeId));
            Optional<StoredResponse> replay = idempotency.replay(userId, key, INVITE_OPERATION, fingerprint);
            if (replay.isPresent()) return replay.get();
            Locked locked = access.lockGroup(actor, groupId, List.of(pre.membership().getId()));
            GroupMembership mine = locked.membership(pre.membership().getId());
            requireManager(mine);
            ExpenseGroup group = locked.group();
            requireActiveGroup(group);
            requireRevision(group.getRevision(), groupRevision, "group");
            Optional<GroupMembership> existing = memberships.findByGroupIdAndUserId(groupId, inviteeId);
            if (existing.isPresent() && existing.get().isActive())
                throw new ApiException(HttpStatus.CONFLICT, ErrorCode.MEMBER_ALREADY_ACTIVE,
                        "This user is already an active member");
            Instant now = GroupViews.now();
            bump(group, now);
            Optional<GroupInvitation> pending = invitations.lockPending(groupId, inviteeId);
            if (pending.isPresent()) {
                GroupInvitation old = pending.get();
                if (!GroupInvitation.EXPIRED.equals(old.effectiveStatus(now)))
                    throw new ApiException(HttpStatus.CONFLICT, ErrorCode.INVITATION_ALREADY_PENDING,
                            "This user already has a pending invitation");
                old.close(GroupInvitation.EXPIRED, now);
                invitations.saveAndFlush(old);
                views.audit(group, "INVITATION_EXPIRED", userId, now).invitation(old).append();
            }
            GroupInvitation invitation = new GroupInvitation();
            invitation.setGroupId(groupId);
            invitation.setInviterMembershipId(mine.getId());
            invitation.setTargetUserId(inviteeId);
            invitation.setStatus(GroupInvitation.PENDING);
            invitation.setPendingGuard((short) 1);
            invitation.setRevision(0);
            invitation.setCreatedAt(now);
            invitation.setExpiresAt(now.plus(INVITATION_TTL));
            invitations.saveAndFlush(invitation);
            views.audit(group, "INVITATION_CREATED", userId, now).invitation(invitation).append();
            InvitationChange result = new InvitationChange(views.invitation(invitation, group, now), group.getRevision());
            return idempotency.record(actor, key, INVITE_OPERATION, fingerprint, HttpStatus.CREATED.value(),
                    ApiResponse.success(result), now);
        });
    }

    public PageResponse<InvitationResponse> groupInvitations(Long userId, Long groupId, Pageable pageable) {
        return access.read(() -> {
            Access found = access.managerAccess(groupId, userId);
            Page<GroupInvitation> page = invitations.findByGroupId(groupId,
                    GroupService.byId(pageable, Sort.Direction.DESC));
            Instant now = GroupViews.now();
            return PageResponse.of(page, views.invitations(page.getContent(), id -> found.group(), now));
        });
    }

    /** The caller's own invitations (target-only), newest first. */
    public PageResponse<InvitationResponse> inbox(Long userId, Pageable pageable) {
        return access.read(() -> {
            Page<GroupInvitation> page = invitations.findByTargetUserId(userId,
                    GroupService.byId(pageable, Sort.Direction.DESC));
            Map<Long, ExpenseGroup> byId = groups.findAllById(page.getContent().stream()
                    .map(GroupInvitation::getGroupId).distinct().toList()).stream()
                    .collect(Collectors.toMap(ExpenseGroup::getId, Function.identity()));
            return PageResponse.of(page, views.invitations(page.getContent(), byId::get, GroupViews.now()));
        });
    }

    /**
     * Accepting reactivates the caller's existing membership row (LEFT or REMOVED) as MEMBER or creates one.
     * Retrying an accepted invitation while active returns the current membership without new rows or events.
     */
    public JoinResponse accept(Long userId, Long invitationId, JsonNode json) {
        access.requireEnabled();
        StrictBody body = StrictBody.of(json, "expectedRevision");
        Long revision = body.revision("expectedRevision");
        body.throwIfInvalid();
        access.requireIdentity(userId);
        GroupInvitation pre = ownInvitation(userId, invitationId);
        Optional<GroupMembership> preMembership = memberships.findByGroupIdAndUserId(pre.getGroupId(), userId);
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of());
            Locked locked = access.lockGroup(actor, pre.getGroupId(),
                    preMembership.map(m -> List.of(m.getId())).orElse(List.of()));
            ExpenseGroup group = locked.group();
            GroupMembership mine = access.lockMembershipOf(group.getId(), userId).orElse(null);
            GroupInvitation invitation = invitations.lockByIdAndGroup(invitationId, group.getId())
                    .orElseThrow(GroupInvitationService::invitationNotFound);
            Instant now = GroupViews.now();
            String status = invitation.effectiveStatus(now);
            if (GroupInvitation.ACCEPTED.equals(status)) {
                if (mine != null && mine.isActive()) return new JoinResponse(views.group(group, mine), false);
                throw alreadyUsed();
            }
            if (GroupInvitation.DECLINED.equals(status)) throw alreadyUsed();
            requireUsable(status);
            requireRevision(invitation.getRevision(), revision, "invitation");
            requireActiveGroup(group);
            bump(group, now);
            invitation.close(GroupInvitation.ACCEPTED, now);
            boolean joined = mine == null || !mine.isActive();
            if (joined) mine = join(group, mine, userId, now, null);
            invitations.saveAndFlush(invitation);
            views.audit(group, "INVITATION_ACCEPTED", userId, now).invitation(invitation).subject(mine).append();
            return new JoinResponse(views.group(group, mine), joined);
        });
    }

    public InvitationResponse decline(Long userId, Long invitationId, JsonNode json) {
        access.requireEnabled();
        StrictBody body = StrictBody.of(json, "expectedRevision");
        Long revision = body.revision("expectedRevision");
        body.throwIfInvalid();
        access.requireIdentity(userId);
        GroupInvitation pre = ownInvitation(userId, invitationId);
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of());
            Locked locked = access.lockGroup(actor, pre.getGroupId(), List.of());
            ExpenseGroup group = locked.group();
            GroupInvitation invitation = invitations.lockByIdAndGroup(invitationId, group.getId())
                    .orElseThrow(GroupInvitationService::invitationNotFound);
            Instant now = GroupViews.now();
            String status = invitation.effectiveStatus(now);
            if (GroupInvitation.DECLINED.equals(status)) return views.invitation(invitation, group, now);
            if (GroupInvitation.ACCEPTED.equals(status)) throw alreadyUsed();
            requireUsable(status);
            requireRevision(invitation.getRevision(), revision, "invitation");
            bump(group, now);
            invitation.close(GroupInvitation.DECLINED, now);
            invitations.saveAndFlush(invitation);
            views.audit(group, "INVITATION_DECLINED", userId, now).invitation(invitation).append();
            return views.invitation(invitation, group, now);
        });
    }

    public InvitationChange revoke(Long userId, Long groupId, Long invitationId, JsonNode json) {
        access.requireEnabled();
        StrictBody body = StrictBody.of(json, "expectedGroupRevision", "expectedRevision");
        Long groupRevision = body.revision("expectedGroupRevision");
        Long revision = body.revision("expectedRevision");
        body.throwIfInvalid();
        Access pre = access.access(groupId, userId);
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of());
            Locked locked = access.lockGroup(actor, groupId, List.of(pre.membership().getId()));
            GroupMembership mine = locked.membership(pre.membership().getId());
            requireManager(mine);
            ExpenseGroup group = locked.group();
            GroupInvitation invitation = invitations.lockByIdAndGroup(invitationId, groupId)
                    .orElseThrow(GroupInvitationService::invitationNotFound);
            Instant now = GroupViews.now();
            String status = invitation.effectiveStatus(now);
            if (GroupInvitation.REVOKED.equals(status))
                return new InvitationChange(views.invitation(invitation, group, now), group.getRevision());
            if (GroupInvitation.ACCEPTED.equals(status) || GroupInvitation.DECLINED.equals(status)) throw alreadyUsed();
            requireUsable(status);
            requireActiveGroup(group);
            requireRevision(group.getRevision(), groupRevision, "group");
            requireRevision(invitation.getRevision(), revision, "invitation");
            bump(group, now);
            invitation.close(GroupInvitation.REVOKED, now);
            invitations.saveAndFlush(invitation);
            views.audit(group, "INVITATION_REVOKED", userId, now).invitation(invitation).append();
            return new InvitationChange(views.invitation(invitation, group, now), group.getRevision());
        });
    }

    // ---------------------------------------------------------------- invite links

    /**
     * Owner/admin creates a reusable seven-day link and receives its code exactly once. A repeated
     * {@code clientRequestId} never returns the code again ({@code INVITE_LINK_SECRET_UNAVAILABLE}); it is checked
     * before the group revision so an ambiguous retry is recognised.
     */
    public CreatedInviteLink createLink(Long userId, Long groupId, JsonNode json) {
        access.requireEnabled();
        StrictBody body = StrictBody.of(json, "expectedGroupRevision", "clientRequestId");
        Long groupRevision = body.revision("expectedGroupRevision");
        String requestId = requestId(body);
        body.throwIfInvalid();
        access.requireIdentity(userId);
        Access pre = access.access(groupId, userId);
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of());
            Locked locked = access.lockGroup(actor, groupId, List.of(pre.membership().getId()));
            GroupMembership mine = locked.membership(pre.membership().getId());
            requireUnusedRequestId(mine, requestId);
            requireManager(mine);
            ExpenseGroup group = locked.group();
            requireActiveGroup(group);
            requireRevision(group.getRevision(), groupRevision, "group");
            Instant now = GroupViews.now();
            bump(group, now);
            return newLink(group, mine, requestId, userId, now);
        });
    }

    /** Atomically revokes a link and creates its replacement with a new code. */
    public CreatedInviteLink rotateLink(Long userId, Long groupId, Long linkId, JsonNode json) {
        access.requireEnabled();
        StrictBody body = StrictBody.of(json, "expectedGroupRevision", "expectedRevision", "clientRequestId");
        Long groupRevision = body.revision("expectedGroupRevision");
        Long revision = body.revision("expectedRevision");
        String requestId = requestId(body);
        body.throwIfInvalid();
        access.requireIdentity(userId);
        Access pre = access.access(groupId, userId);
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of());
            Locked locked = access.lockGroup(actor, groupId, List.of(pre.membership().getId()));
            GroupMembership mine = locked.membership(pre.membership().getId());
            requireUnusedRequestId(mine, requestId);
            requireManager(mine);
            ExpenseGroup group = locked.group();
            GroupInviteLink old = links.lockByIdAndGroup(linkId, groupId).orElseThrow(GroupInvitationService::invitationNotFound);
            requireActiveGroup(group);
            requireRevision(group.getRevision(), groupRevision, "group");
            requireRevision(old.getRevision(), revision, "invite link");
            if (GroupInviteLink.REVOKED.equals(old.getStatus())) throw revoked();
            Instant now = GroupViews.now();
            bump(group, now);
            GroupService.revokeLink(old, now);
            links.saveAndFlush(old);
            views.audit(group, "LINK_REVOKED", userId, now).link(old).append();
            return newLink(group, mine, requestId, userId, now);
        });
    }

    public InviteLinkChange revokeLink(Long userId, Long groupId, Long linkId, JsonNode json) {
        access.requireEnabled();
        StrictBody body = StrictBody.of(json, "expectedGroupRevision", "expectedRevision");
        Long groupRevision = body.revision("expectedGroupRevision");
        Long revision = body.revision("expectedRevision");
        body.throwIfInvalid();
        Access pre = access.access(groupId, userId);
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of());
            Locked locked = access.lockGroup(actor, groupId, List.of(pre.membership().getId()));
            GroupMembership mine = locked.membership(pre.membership().getId());
            requireManager(mine);
            ExpenseGroup group = locked.group();
            GroupInviteLink link = links.lockByIdAndGroup(linkId, groupId).orElseThrow(GroupInvitationService::invitationNotFound);
            Instant now = GroupViews.now();
            if (GroupInviteLink.REVOKED.equals(link.getStatus()))
                return new InviteLinkChange(views.link(link, now), group.getRevision());
            requireActiveGroup(group);
            requireRevision(group.getRevision(), groupRevision, "group");
            requireRevision(link.getRevision(), revision, "invite link");
            bump(group, now);
            GroupService.revokeLink(link, now);
            links.saveAndFlush(link);
            views.audit(group, "LINK_REVOKED", userId, now).link(link).append();
            return new InviteLinkChange(views.link(link, now), group.getRevision());
        });
    }

    public PageResponse<InviteLinkResponse> listLinks(Long userId, Long groupId, Pageable pageable) {
        return access.read(() -> {
            access.managerAccess(groupId, userId);
            Page<GroupInviteLink> page = links.findByGroupId(groupId, GroupService.byId(pageable, Sort.Direction.DESC));
            Instant now = GroupViews.now();
            return PageResponse.of(page, link -> views.link(link, now));
        });
    }

    /** Shows only the group name/type, link expiry and the caller's own membership status; never members or history. */
    public InviteLinkPreview preview(Long userId, JsonNode json) {
        String code = linkCode(userId, json);
        return access.read(() -> {
            GroupInviteLink link = links.findByCodeHash(sha256(code)).orElseThrow(GroupInvitationService::invitationNotFound);
            requireLinkUsable(link, GroupViews.now());
            ExpenseGroup group = groups.findById(link.getGroupId()).orElseThrow(GroupInvitationService::invitationNotFound);
            String mine = memberships.findByGroupIdAndUserId(group.getId(), userId).map(GroupMembership::getStatus)
                    .orElse(null);
            return new InviteLinkPreview(group.getName(), group.getGroupType(), link.getExpiresAt(), mine);
        });
    }

    /**
     * Explicit membership consent. A voluntarily departed member's row is reactivated as MEMBER; a removed member
     * needs a new targeted invitation ({@code READMISSION_INVITE_REQUIRED}); an active member gets their membership.
     */
    public JoinResponse acceptLink(Long userId, JsonNode json) {
        String code = linkCode(userId, json);
        GroupInviteLink pre = links.findByCodeHash(sha256(code)).orElseThrow(GroupInvitationService::invitationNotFound);
        Optional<GroupMembership> preMembership = memberships.findByGroupIdAndUserId(pre.getGroupId(), userId);
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of());
            Locked locked = access.lockGroup(actor, pre.getGroupId(),
                    preMembership.map(m -> List.of(m.getId())).orElse(List.of()));
            ExpenseGroup group = locked.group();
            GroupMembership mine = access.lockMembershipOf(group.getId(), userId).orElse(null);
            GroupInviteLink link = links.lockByIdAndGroup(pre.getId(), group.getId())
                    .orElseThrow(GroupInvitationService::invitationNotFound);
            Instant now = GroupViews.now();
            requireLinkUsable(link, now);
            if (mine != null && mine.isActive()) return new JoinResponse(views.group(group, mine), false);
            requireActiveGroup(group);
            if (mine != null && GroupMembership.REMOVED.equals(mine.getStatus()))
                throw new ApiException(HttpStatus.CONFLICT, ErrorCode.READMISSION_INVITE_REQUIRED,
                        "An owner or admin must invite you again to rejoin this group");
            bump(group, now);
            mine = join(group, mine, userId, now, link);
            return new JoinResponse(views.group(group, mine), true);
        });
    }

    // ---------------------------------------------------------------- helpers

    private GroupMembership join(ExpenseGroup group, GroupMembership existing, Long userId, Instant now,
                                 GroupInviteLink viaLink) {
        GroupMembership membership = existing;
        String event;
        String previousStatus = null;
        if (membership == null) {
            membership = new GroupMembership();
            membership.setGroupId(group.getId());
            membership.setUserId(userId);
            membership.setRevision(0);
            membership.setFirstJoinedAt(now);
            event = "MEMBER_JOINED";
        } else {
            previousStatus = membership.getStatus();
            membership.setRevision(membership.getRevision() + 1);
            membership.setLeftAt(null);
            event = "MEMBER_REJOINED";
        }
        membership.assignRole(GroupMembership.MEMBER);
        membership.setStatus(GroupMembership.ACTIVE);
        membership.setJoinedAt(now);
        memberships.saveAndFlush(membership);
        GroupViews.Audit audit = views.audit(group, event, userId, now).subject(membership)
                .roles(null, GroupMembership.MEMBER).statuses(previousStatus, GroupMembership.ACTIVE);
        if (viaLink != null) audit.link(viaLink);
        audit.append();
        return membership;
    }

    private CreatedInviteLink newLink(ExpenseGroup group, GroupMembership creator, String requestId, Long userId,
                                      Instant now) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String code = "G-" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        GroupInviteLink link = new GroupInviteLink();
        link.setGroupId(group.getId());
        link.setCreatorMembershipId(creator.getId());
        link.setClientRequestId(requestId);
        link.setCodeHash(sha256(code));
        link.setStatus(GroupInviteLink.ACTIVE);
        link.setRevision(0);
        link.setCreatedAt(now);
        link.setExpiresAt(now.plus(INVITATION_TTL));
        links.saveAndFlush(link);
        views.audit(group, "LINK_CREATED", userId, now).link(link).append();
        return new CreatedInviteLink(views.link(link, now), code, group.getRevision());
    }

    private void requireUnusedRequestId(GroupMembership creator, String requestId) {
        if (creator != null && links.findByCreatorMembershipIdAndClientRequestId(creator.getId(), requestId).isPresent())
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.INVITE_LINK_SECRET_UNAVAILABLE,
                    "This link request was already processed; its code cannot be shown again. Revoke it and create another");
    }

    private static String requestId(StrictBody body) {
        String raw = body.text("clientRequestId", true);
        if (raw == null) return null;
        String lower = raw.toLowerCase(Locale.ROOT);
        if (!UUID_TEXT.matcher(lower).matches()) {
            body.reject("clientRequestId", "Client request ID must be a UUID");
            return null;
        }
        return UUID.fromString(lower).toString();
    }

    /** Validates the body, gate, identity and rate limit; every malformed or unknown code is the same not-found. */
    private String linkCode(Long userId, JsonNode json) {
        access.requireEnabled();
        StrictBody body = StrictBody.of(json, "code");
        String code = body.text("code", true);
        body.throwIfInvalid();
        access.requireIdentity(userId);
        limiter.consume(userId, GroupIdentityRateLimiter.Scope.INVITE_LINK);
        if (!LINK_CODE.matcher(code).matches()) throw invitationNotFound();
        return code;
    }

    private Optional<GroupIdentity> resolveTarget(String kind, String value) {
        return switch (kind) {
            case "GROUP_USER_REF" -> GROUP_USER_REF.matcher(value).matches()
                    ? identities.findByGroupUserRef(value) : Optional.empty();
            case "USERNAME" -> USERNAME.matcher(value).matches()
                    ? identities.findByUsername(value.toLowerCase(Locale.ROOT)) : Optional.empty();
            default -> USER_CODE.matcher(value).matches() ? identities.findByUserCode(value) : Optional.empty();
        };
    }

    private GroupInvitation ownInvitation(Long userId, Long invitationId) {
        return invitations.findById(invitationId).filter(i -> i.getTargetUserId().equals(userId))
                .orElseThrow(GroupInvitationService::invitationNotFound);
    }

    private static void requireUsable(String status) {
        if (GroupInvitation.REVOKED.equals(status)) throw revoked();
        if (GroupInvitation.EXPIRED.equals(status)) throw expired();
    }

    private static void requireLinkUsable(GroupInviteLink link, Instant now) {
        String status = link.effectiveStatus(now);
        if (GroupInviteLink.REVOKED.equals(status)) throw revoked();
        if (GroupInviteLink.EXPIRED.equals(status)) throw expired();
    }

    private static void bump(ExpenseGroup group, Instant now) {
        GroupService.bump(group, now);
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    static ApiException invitationNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.GROUP_INVITATION_NOT_FOUND, "Invitation not found");
    }

    private static ApiException alreadyUsed() {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.INVITATION_ALREADY_USED, "This invitation was already used");
    }

    private static ApiException revoked() {
        return new ApiException(HttpStatus.GONE, ErrorCode.INVITATION_REVOKED, "This invitation was revoked");
    }

    private static ApiException expired() {
        return new ApiException(HttpStatus.GONE, ErrorCode.INVITATION_EXPIRED, "This invitation has expired");
    }

    record InvitePayload(String schema, Long groupId, Long expectedGroupRevision, String kind, String value) {}
}
