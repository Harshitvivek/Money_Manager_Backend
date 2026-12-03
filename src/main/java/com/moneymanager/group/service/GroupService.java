package com.moneymanager.group.service;

import static com.moneymanager.group.service.GroupAccess.requireActiveGroup;
import static com.moneymanager.group.service.GroupAccess.requireManager;
import static com.moneymanager.group.service.GroupAccess.requireOwner;
import static com.moneymanager.group.service.GroupAccess.requireRevision;

import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.group.dto.GroupDtos.ActivityResponse;
import com.moneymanager.group.dto.GroupDtos.CategoryChange;
import com.moneymanager.group.dto.GroupDtos.CategoryResponse;
import com.moneymanager.group.dto.GroupDtos.GroupResponse;
import com.moneymanager.group.dto.GroupDtos.MembershipChange;
import com.moneymanager.group.dto.GroupDtos.MembershipResponse;
import com.moneymanager.group.dto.GroupDtos.PageResponse;
import com.moneymanager.group.dto.StrictBody;
import com.moneymanager.group.entity.ExpenseGroup;
import com.moneymanager.group.entity.GroupAuditEvent;
import com.moneymanager.group.entity.GroupBusinessEntity;
import com.moneymanager.group.entity.GroupCategory;
import com.moneymanager.group.entity.GroupInvitation;
import com.moneymanager.group.entity.GroupInviteLink;
import com.moneymanager.group.entity.GroupMembership;
import com.moneymanager.group.repository.ExpenseGroupRepository;
import com.moneymanager.group.repository.GroupAuditEventRepository;
import com.moneymanager.group.repository.GroupBusinessEntityRepository;
import com.moneymanager.group.repository.GroupCategoryRepository;
import com.moneymanager.group.repository.GroupInvitationRepository;
import com.moneymanager.group.repository.GroupInviteLinkRepository;
import com.moneymanager.group.repository.GroupMembershipRepository;
import com.moneymanager.group.repository.GroupSettlementReceiptRepository;
import com.moneymanager.group.service.GroupAccess.Access;
import com.moneymanager.group.service.GroupAccess.Locked;
import com.moneymanager.transaction.service.FinancialIdempotencyStore;
import com.moneymanager.transaction.service.FinancialIdempotencyStore.StoredResponse;
import com.moneymanager.user.entity.User;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

@Service
public class GroupService {
    public static final String CREATE_OPERATION = "GROUP_CREATE";
    private static final String CREATE_SCHEMA = "group.create.v1";
    static final Set<String> TYPES = Set.of("SHARED_EXPENSES", "BUSINESS_EXPENSES");
    /** Invitation and link events are visible to the owner/admins only; ordinary members see the rest. */
    static final Set<String> MEMBER_VISIBLE_EVENTS = Set.of("GROUP_CREATED", "GROUP_UPDATED", "GROUP_ARCHIVED",
            "GROUP_RESTORED", "MEMBER_JOINED", "MEMBER_REJOINED", "MEMBER_LEFT", "MEMBER_REMOVED", "ROLE_CHANGED",
            "OWNERSHIP_TRANSFERRED", "CATEGORY_CREATED", "CATEGORY_UPDATED");
    static final Set<String> ALL_EVENTS = Set.of("GROUP_CREATED", "GROUP_UPDATED", "GROUP_ARCHIVED", "GROUP_RESTORED",
            "MEMBER_JOINED", "MEMBER_REJOINED", "MEMBER_LEFT", "MEMBER_REMOVED", "ROLE_CHANGED", "OWNERSHIP_TRANSFERRED",
            "INVITATION_CREATED", "INVITATION_ACCEPTED", "INVITATION_DECLINED", "INVITATION_REVOKED",
            "INVITATION_EXPIRED", "LINK_CREATED", "LINK_REVOKED", "CATEGORY_CREATED", "CATEGORY_UPDATED");

    private final GroupAccess access;
    private final GroupViews views;
    private final ExpenseGroupRepository groups;
    private final GroupMembershipRepository memberships;
    private final GroupCategoryRepository categories;
    private final GroupInvitationRepository invitations;
    private final GroupInviteLinkRepository links;
    private final GroupAuditEventRepository audit;
    private final FinancialIdempotencyStore idempotency;
    private final GroupBusinessEntityRepository businessEntities;
    private final GroupExpenseService expenses;
    private final GroupSettlementReceiptRepository receipts;

    public GroupService(GroupAccess access, GroupViews views, ExpenseGroupRepository groups,
                        GroupMembershipRepository memberships, GroupCategoryRepository categories,
                        GroupInvitationRepository invitations, GroupInviteLinkRepository links,
                        GroupAuditEventRepository audit, FinancialIdempotencyStore idempotency,
                        GroupBusinessEntityRepository businessEntities, GroupExpenseService expenses,
                        GroupSettlementReceiptRepository receipts) {
        this.access = access;
        this.views = views;
        this.groups = groups;
        this.memberships = memberships;
        this.categories = categories;
        this.invitations = invitations;
        this.links = links;
        this.audit = audit;
        this.idempotency = idempotency;
        this.businessEntities = businessEntities;
        this.expenses = expenses;
        this.receipts = receipts;
    }

    // ---------------------------------------------------------------- groups

    /** Creates a group with the caller as its active owner. Requires an Idempotency-Key. */
    public StoredResponse create(Long userId, String key, JsonNode json) {
        access.requireEnabled();
        FinancialIdempotencyStore.validateKey(key);
        StrictBody body = StrictBody.of(json, "name", "description", "type", "currency");
        String name = name(body, "name", true);
        String description = description(body);
        String type = body.text("type", true);
        String currency = body.text("currency", true);
        body.throwIfInvalid();
        if (!TYPES.contains(type))
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_GROUP_TYPE, "Invalid group type",
                    Map.of("type", "Type must be SHARED_EXPENSES or BUSINESS_EXPENSES"));
        if (!"INR".equals(currency))
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_CURRENCY, "Invalid currency",
                    Map.of("currency", "Currency must be INR"));
        access.requireIdentity(userId);
        String fingerprint = idempotency.fingerprint(new CreatePayload(CREATE_SCHEMA, name, description, type, currency));
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of());
            Optional<StoredResponse> replay = idempotency.replay(userId, key, CREATE_OPERATION, fingerprint);
            if (replay.isPresent()) return replay.get();
            Instant now = GroupViews.now();
            ExpenseGroup group = new ExpenseGroup();
            group.setName(name);
            group.setDescription(description);
            group.setGroupType(type);
            group.setCurrency(currency);
            group.setStatus(ExpenseGroup.ACTIVE);
            group.setRevision(0);
            group.setCreatedByUserId(userId);
            group.setCreatedAt(now);
            group.setUpdatedAt(now);
            groups.saveAndFlush(group);
            if (GroupExpenseService.isBusiness(group)) {
                GroupBusinessEntity entity = new GroupBusinessEntity();
                entity.setGroupId(group.getId());
                entity.setCreatedAt(now);
                businessEntities.saveAndFlush(entity);
            }
            GroupMembership owner = new GroupMembership();
            owner.setGroupId(group.getId());
            owner.setUserId(userId);
            owner.assignRole(GroupMembership.OWNER);
            owner.setStatus(GroupMembership.ACTIVE);
            owner.setRevision(0);
            owner.setFirstJoinedAt(now);
            owner.setJoinedAt(now);
            memberships.saveAndFlush(owner);
            views.audit(group, "GROUP_CREATED", userId, now).subject(owner).roles(null, GroupMembership.OWNER)
                    .statuses(null, GroupMembership.ACTIVE).append();
            return idempotency.record(actor, key, CREATE_OPERATION, fingerprint, HttpStatus.CREATED.value(),
                    ApiResponse.success(views.group(group, owner)), now);
        });
    }

    /** The caller's memberships of any status, newest first. Former members see only the group summary. */
    public PageResponse<GroupResponse> list(Long userId, Pageable pageable) {
        return access.read(() -> {
            Page<GroupMembership> page = memberships.findByUserId(userId, byId(pageable, Sort.Direction.DESC));
            Map<Long, ExpenseGroup> byId = groups.findAllById(page.getContent().stream()
                    .map(GroupMembership::getGroupId).toList()).stream()
                    .collect(Collectors.toMap(ExpenseGroup::getId, Function.identity()));
            var people = views.people(page.getContent().stream().map(GroupMembership::getUserId).toList());
            return PageResponse.of(page, m -> views.group(byId.get(m.getGroupId()), m, people));
        });
    }

    public GroupResponse get(Long userId, Long groupId) {
        return access.read(() -> {
            Access found = access.access(groupId, userId);
            return views.group(found.group(), found.membership());
        });
    }

    public GroupResponse update(Long userId, Long groupId, JsonNode json) {
        access.requireEnabled();
        StrictBody body = StrictBody.of(json, "expectedRevision", "name", "description");
        Long expected = body.revision("expectedRevision");
        String name = body.has("name") ? name(body, "name", true) : null;
        boolean descriptionPresent = json != null && json.isObject() && json.has("description");
        String description = description(body);
        if (!body.has("name") && !descriptionPresent && body.valid())
            body.reject("name", "Provide a name or description to change");
        body.throwIfInvalid();
        Access pre = access.access(groupId, userId);
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of());
            Locked locked = access.lockGroup(actor, groupId, List.of(pre.membership().getId()));
            GroupMembership mine = locked.membership(pre.membership().getId());
            requireManager(mine);
            ExpenseGroup group = locked.group();
            requireActiveGroup(group);
            requireRevision(group.getRevision(), expected, "group");
            boolean changed = false;
            if (name != null && !name.equals(group.getName())) {
                group.setName(name);
                changed = true;
            }
            if (descriptionPresent && !java.util.Objects.equals(description, group.getDescription())) {
                group.setDescription(description);
                changed = true;
            }
            if (changed) {
                Instant now = GroupViews.now();
                bump(group, now);
                views.audit(group, "GROUP_UPDATED", userId, now).append();
            }
            return views.group(group, mine);
        });
    }

    /**
     * Owner-only. Revokes pending invitations and active links and blocks membership/invitation/category changes.
     * In a business group every employee with a nonzero claim balance must keep an active owner/admin other than
     * themselves to act for the business later; otherwise {@code BUSINESS_REPRESENTATIVE_REQUIRED}.
     */
    public GroupResponse archive(Long userId, Long groupId, JsonNode json) {
        access.requireEnabled();
        StrictBody body = StrictBody.of(json, "expectedRevision");
        Long expected = body.revision("expectedRevision");
        body.throwIfInvalid();
        Access pre = access.access(groupId, userId);
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of());
            Locked locked = access.lockGroup(actor, groupId, List.of(pre.membership().getId()));
            GroupMembership mine = locked.membership(pre.membership().getId());
            requireOwner(mine);
            ExpenseGroup group = locked.group();
            requireActiveGroup(group);
            requireRevision(group.getRevision(), expected, "group");
            if (GroupExpenseService.isBusiness(group)) requireBusinessRepresentatives(groupId);
            Instant now = GroupViews.now();
            bump(group, now);
            group.setStatus(ExpenseGroup.ARCHIVED);
            group.setArchivedAt(now);
            groups.saveAndFlush(group);
            for (GroupInvitation invitation : invitations.lockAllPending(groupId)) {
                boolean expired = GroupInvitation.EXPIRED.equals(invitation.effectiveStatus(now));
                invitation.close(expired ? GroupInvitation.EXPIRED : GroupInvitation.REVOKED, now);
                views.audit(group, expired ? "INVITATION_EXPIRED" : "INVITATION_REVOKED", userId, now)
                        .invitation(invitation).append();
            }
            for (GroupInviteLink link : links.lockAllActive(groupId)) {
                revokeLink(link, now);
                views.audit(group, "LINK_REVOKED", userId, now).link(link).append();
            }
            views.audit(group, "GROUP_ARCHIVED", userId, now).statuses(ExpenseGroup.ACTIVE, ExpenseGroup.ARCHIVED).append();
            return views.group(group, mine);
        });
    }

    /**
     * Each employee owed (or owing) a business balance, or holding a confirmed reimbursement receipt that is not fully
     * compensated (a later compensation would need a business-side confirmation), needs an active owner/admin other
     * than themselves.
     */
    private void requireBusinessRepresentatives(Long groupId) {
        List<Long> managers = memberships.findActiveManagers(groupId).stream().map(GroupMembership::getId).toList();
        Set<Long> employees = new LinkedHashSet<>(expenses.businessClaimBalances(groupId).keySet());
        employees.addAll(receipts.employeesWithOpenBusinessReceipts(groupId));
        for (Long employee : employees) {
            if (managers.stream().noneMatch(id -> !id.equals(employee)))
                throw new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_REPRESENTATIVE_REQUIRED,
                        "Appoint another admin to act for the business before archiving: a member's claim needs a"
                                + " representative other than themselves");
        }
    }

    /** Owner-only. Reopens the group; memberships and history are unchanged and revoked links stay revoked. */
    public GroupResponse restore(Long userId, Long groupId, JsonNode json) {
        access.requireEnabled();
        StrictBody body = StrictBody.of(json, "expectedRevision");
        Long expected = body.revision("expectedRevision");
        body.throwIfInvalid();
        Access pre = access.access(groupId, userId);
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of());
            Locked locked = access.lockGroup(actor, groupId, List.of(pre.membership().getId()));
            GroupMembership mine = locked.membership(pre.membership().getId());
            requireOwner(mine);
            ExpenseGroup group = locked.group();
            if (group.isActive())
                throw new ApiException(HttpStatus.CONFLICT, ErrorCode.GROUP_NOT_ARCHIVED, "This group is not archived");
            requireRevision(group.getRevision(), expected, "group");
            Instant now = GroupViews.now();
            bump(group, now);
            group.setStatus(ExpenseGroup.ACTIVE);
            group.setArchivedAt(null);
            views.audit(group, "GROUP_RESTORED", userId, now).statuses(ExpenseGroup.ARCHIVED, ExpenseGroup.ACTIVE).append();
            return views.group(group, mine);
        });
    }

    // ---------------------------------------------------------------- members

    public PageResponse<MembershipResponse> members(Long userId, Long groupId, String status, String search, Pageable pageable) {
        if (status != null && !Set.of(GroupMembership.ACTIVE, GroupMembership.LEFT, GroupMembership.REMOVED).contains(status))
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, "Request validation failed",
                    Map.of("status", "Status must be ACTIVE, LEFT or REMOVED"));
        String term = optionSearch(search);
        return access.read(() -> {
            access.activeAccess(groupId, userId);
            Pageable sorted = byId(pageable, Sort.Direction.ASC);
            Page<GroupMembership> page = term != null ? memberships.search(groupId, status,
                    term.replace("!", "!!").replace("%", "!%").replace("_", "!_"), sorted)
                    : status == null ? memberships.findByGroupId(groupId, sorted)
                    : memberships.findByGroupIdAndStatus(groupId, status, sorted);
            GroupViews.People people = views.people(page.getContent().stream().map(GroupMembership::getUserId).toList());
            return PageResponse.of(page, m -> views.membership(m, people));
        });
    }

    /** Owner-only: switch an active non-owner between ADMIN and MEMBER. */
    public MembershipChange changeRole(Long userId, Long groupId, Long membershipId, JsonNode json) {
        access.requireEnabled();
        StrictBody body = StrictBody.of(json, "expectedGroupRevision", "expectedMemberRevision", "role");
        Long groupRevision = body.revision("expectedGroupRevision");
        Long memberRevision = body.revision("expectedMemberRevision");
        String role = body.text("role", true);
        if (role != null && !Set.of(GroupMembership.ADMIN, GroupMembership.MEMBER).contains(role))
            body.reject("role", "Role must be ADMIN or MEMBER; use transfer-owner to change the owner");
        body.throwIfInvalid();
        Access pre = access.access(groupId, userId);
        GroupMembership target = access.memberInGroup(groupId, membershipId);
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of(target.getUserId()));
            Locked locked = access.lockGroup(actor, groupId, List.of(pre.membership().getId(), membershipId));
            GroupMembership mine = locked.membership(pre.membership().getId());
            GroupMembership subject = locked.membership(membershipId);
            requireOwner(mine);
            ExpenseGroup group = locked.group();
            requireActiveGroup(group);
            requireRevision(group.getRevision(), groupRevision, "group");
            requireRevision(subject.getRevision(), memberRevision, "member");
            if (!subject.isActive()) throw memberInactive();
            if (subject.getId().equals(mine.getId()))
                throw GroupAccess.permissionDenied("Transfer ownership instead of changing your own role");
            if (!role.equals(subject.getRole())) {
                Instant now = GroupViews.now();
                String previous = subject.getRole();
                subject.assignRole(role);
                subject.setRevision(subject.getRevision() + 1);
                bump(group, now);
                views.audit(group, "ROLE_CHANGED", userId, now).subject(subject).roles(previous, role).append();
            }
            return new MembershipChange(views.group(group, mine), views.membership(subject));
        });
    }

    /** Owner-only. The previous owner stays an active ADMIN. */
    public MembershipChange transferOwner(Long userId, Long groupId, JsonNode json) {
        access.requireEnabled();
        StrictBody body = StrictBody.of(json, "expectedGroupRevision", "expectedMemberRevision", "newOwnerMembershipId");
        Long groupRevision = body.revision("expectedGroupRevision");
        Long memberRevision = body.revision("expectedMemberRevision");
        Long targetId = body.id("newOwnerMembershipId");
        body.throwIfInvalid();
        Access pre = access.access(groupId, userId);
        GroupMembership target = access.memberInGroup(groupId, targetId);
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of(target.getUserId()));
            Locked locked = access.lockGroup(actor, groupId, List.of(pre.membership().getId(), targetId));
            GroupMembership mine = locked.membership(pre.membership().getId());
            GroupMembership subject = locked.membership(targetId);
            requireOwner(mine);
            ExpenseGroup group = locked.group();
            requireActiveGroup(group);
            requireRevision(group.getRevision(), groupRevision, "group");
            requireRevision(subject.getRevision(), memberRevision, "member");
            if (!subject.isActive()) throw memberInactive();
            if (subject.getId().equals(mine.getId()))
                throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, "Request validation failed",
                        Map.of("newOwnerMembershipId", "Choose another active member"));
            Instant now = GroupViews.now();
            String subjectPrevious = subject.getRole();
            // Clear the old owner's guard first so the one-owner unique index never sees two owners.
            mine.assignRole(GroupMembership.ADMIN);
            mine.setRevision(mine.getRevision() + 1);
            memberships.saveAndFlush(mine);
            subject.assignRole(GroupMembership.OWNER);
            subject.setRevision(subject.getRevision() + 1);
            memberships.saveAndFlush(subject);
            bump(group, now);
            views.audit(group, "ROLE_CHANGED", userId, now).subject(mine)
                    .roles(GroupMembership.OWNER, GroupMembership.ADMIN).append();
            views.audit(group, "OWNERSHIP_TRANSFERRED", userId, now).subject(subject)
                    .roles(subjectPrevious, GroupMembership.OWNER).append();
            return new MembershipChange(views.group(group, mine), views.membership(subject));
        });
    }

    /**
     * Owner removes any non-owner; an admin removes ordinary members only. The row is kept (status REMOVED) with all
     * history; any pending invitation for that user is revoked so readmission needs a new explicit invitation.
     */
    public MembershipChange remove(Long userId, Long groupId, Long membershipId, JsonNode json) {
        access.requireEnabled();
        StrictBody body = StrictBody.of(json, "expectedGroupRevision", "expectedMemberRevision");
        Long groupRevision = body.revision("expectedGroupRevision");
        Long memberRevision = body.revision("expectedMemberRevision");
        body.throwIfInvalid();
        Access pre = access.access(groupId, userId);
        GroupMembership target = access.memberInGroup(groupId, membershipId);
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of(target.getUserId()));
            Locked locked = access.lockGroup(actor, groupId, List.of(pre.membership().getId(), membershipId));
            GroupMembership mine = locked.membership(pre.membership().getId());
            GroupMembership subject = locked.membership(membershipId);
            requireManager(mine);
            ExpenseGroup group = locked.group();
            requireActiveGroup(group);
            if (subject.getId().equals(mine.getId())) {
                if (mine.isOwner()) throw ownerTransferRequired();
                throw GroupAccess.permissionDenied("Use leave to exit the group yourself");
            }
            if (subject.isActive() && (GroupMembership.OWNER.equals(subject.getRole())
                    || (!mine.isOwner() && GroupMembership.ADMIN.equals(subject.getRole()))))
                throw GroupAccess.permissionDenied("Admins cannot remove the owner or other admins");
            requireRevision(group.getRevision(), groupRevision, "group");
            requireRevision(subject.getRevision(), memberRevision, "member");
            if (!subject.isActive()) throw memberInactive();
            Instant now = GroupViews.now();
            String previousRole = subject.getRole();
            deactivate(subject, GroupMembership.REMOVED, now);
            bump(group, now);
            views.audit(group, "MEMBER_REMOVED", userId, now).subject(subject).roles(previousRole, subject.getRole())
                    .statuses(GroupMembership.ACTIVE, GroupMembership.REMOVED).append();
            invitations.lockPending(groupId, subject.getUserId()).ifPresent(invitation -> {
                invitation.close(GroupInvitation.REVOKED, now);
                views.audit(group, "INVITATION_REVOKED", userId, now).invitation(invitation).append();
            });
            return new MembershipChange(views.group(group, mine), views.membership(subject));
        });
    }

    /** Admins and members may leave an active group; the owner must transfer ownership first. */
    public MembershipChange leave(Long userId, Long groupId, JsonNode json) {
        access.requireEnabled();
        StrictBody body = StrictBody.of(json, "expectedGroupRevision", "expectedMemberRevision");
        Long groupRevision = body.revision("expectedGroupRevision");
        Long memberRevision = body.revision("expectedMemberRevision");
        body.throwIfInvalid();
        Access pre = access.access(groupId, userId);
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of());
            Locked locked = access.lockGroup(actor, groupId, List.of(pre.membership().getId()));
            GroupMembership mine = locked.membership(pre.membership().getId());
            if (!mine.isActive()) throw memberInactive();
            if (mine.isOwner()) throw ownerTransferRequired();
            ExpenseGroup group = locked.group();
            requireActiveGroup(group);
            requireRevision(group.getRevision(), groupRevision, "group");
            requireRevision(mine.getRevision(), memberRevision, "member");
            Instant now = GroupViews.now();
            String previousRole = mine.getRole();
            deactivate(mine, GroupMembership.LEFT, now);
            bump(group, now);
            views.audit(group, "MEMBER_LEFT", userId, now).subject(mine).roles(previousRole, mine.getRole())
                    .statuses(GroupMembership.ACTIVE, GroupMembership.LEFT).append();
            return new MembershipChange(views.group(group, mine), views.membership(mine));
        });
    }

    // ---------------------------------------------------------------- activity

    /**
     * Active owner/admins see every lifecycle event; active members see all but invitation/link events; a former
     * member sees only events about their own membership.
     */
    public PageResponse<ActivityResponse> activity(Long userId, Long groupId, Pageable pageable) {
        return access.read(() -> {
            Access found = access.access(groupId, userId);
            GroupMembership mine = found.membership();
            Pageable sorted = byId(pageable, Sort.Direction.DESC);
            Page<GroupAuditEvent> page;
            if (!mine.isActive()) page = audit.findOwn(groupId, mine.getId(), sorted);
            else page = audit.findVisible(groupId, mine.isManager() ? ALL_EVENTS : MEMBER_VISIBLE_EVENTS, sorted);
            return PageResponse.of(page, views.activity(page.getContent()));
        });
    }

    // ---------------------------------------------------------------- categories

    public PageResponse<CategoryResponse> categories(Long userId, Long groupId, String status, String search, Pageable pageable) {
        if (status != null && !Set.of(GroupCategory.ACTIVE, GroupCategory.INACTIVE).contains(status))
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, "Request validation failed",
                    Map.of("status", "Status must be ACTIVE or INACTIVE"));
        String term = optionSearch(search);
        return access.read(() -> {
            access.activeAccess(groupId, userId);
            Pageable sorted = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
                    Sort.by(Sort.Order.asc("name"), Sort.Order.asc("id")));
            Page<GroupCategory> page = term != null
                    ? status == null ? categories.findByGroupIdAndNameContainingIgnoreCase(groupId, term, sorted)
                    : categories.findByGroupIdAndStatusAndNameContainingIgnoreCase(groupId, status, term, sorted)
                    : status == null ? categories.findByGroupId(groupId, sorted)
                    : categories.findByGroupIdAndStatus(groupId, status, sorted);
            return PageResponse.of(page, views::category);
        });
    }

    private static String optionSearch(String search) {
        if (search == null || search.isBlank()) return null;
        if (search.length() > 100)
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, "Request validation failed",
                    Map.of("search", "Search must be at most 100 characters"));
        return search.trim();
    }

    public CategoryChange createCategory(Long userId, Long groupId, JsonNode json) {
        access.requireEnabled();
        StrictBody body = StrictBody.of(json, "expectedGroupRevision", "name");
        Long groupRevision = body.revision("expectedGroupRevision");
        String name = name(body, "name", true);
        body.throwIfInvalid();
        Access pre = access.access(groupId, userId);
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of());
            Locked locked = access.lockGroup(actor, groupId, List.of(pre.membership().getId()));
            GroupMembership mine = locked.membership(pre.membership().getId());
            requireManager(mine);
            ExpenseGroup group = locked.group();
            requireActiveGroup(group);
            requireRevision(group.getRevision(), groupRevision, "group");
            String key = nameKey(name);
            if (categories.findByGroupIdAndNameKey(groupId, key).isPresent()) throw categoryNameTaken();
            Instant now = GroupViews.now();
            GroupCategory category = new GroupCategory();
            category.setGroupId(groupId);
            category.setName(name);
            category.setNameKey(key);
            category.setStatus(GroupCategory.ACTIVE);
            category.setRevision(0);
            category.setCreatedByMembershipId(mine.getId());
            category.setCreatedAt(now);
            category.setUpdatedAt(now);
            categories.saveAndFlush(category);
            bump(group, now);
            views.audit(group, "CATEGORY_CREATED", userId, now).category(category).append();
            return new CategoryChange(views.category(category), group.getRevision());
        });
    }

    public CategoryChange updateCategory(Long userId, Long groupId, Long categoryId, JsonNode json) {
        access.requireEnabled();
        StrictBody body = StrictBody.of(json, "expectedGroupRevision", "expectedRevision", "name", "status");
        Long groupRevision = body.revision("expectedGroupRevision");
        Long revision = body.revision("expectedRevision");
        String name = body.has("name") ? name(body, "name", true) : null;
        String status = body.text("status", false);
        if (status != null && !Set.of(GroupCategory.ACTIVE, GroupCategory.INACTIVE).contains(status))
            body.reject("status", "Status must be ACTIVE or INACTIVE");
        if (!body.has("name") && !body.has("status") && body.valid())
            body.reject("name", "Provide a name or status to change");
        body.throwIfInvalid();
        Access pre = access.access(groupId, userId);
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of());
            Locked locked = access.lockGroup(actor, groupId, List.of(pre.membership().getId()));
            GroupMembership mine = locked.membership(pre.membership().getId());
            requireManager(mine);
            ExpenseGroup group = locked.group();
            GroupCategory category = categories.lockByIdAndGroup(categoryId, groupId).orElseThrow(() ->
                    new ApiException(HttpStatus.NOT_FOUND, ErrorCode.GROUP_CATEGORY_NOT_FOUND, "Group category not found"));
            requireActiveGroup(group);
            requireRevision(group.getRevision(), groupRevision, "group");
            requireRevision(category.getRevision(), revision, "category");
            boolean changed = false;
            if (name != null && !name.equals(category.getName())) {
                String key = nameKey(name);
                Optional<GroupCategory> clash = categories.findByGroupIdAndNameKey(groupId, key);
                if (clash.isPresent() && !clash.get().getId().equals(categoryId)) throw categoryNameTaken();
                category.setName(name);
                category.setNameKey(key);
                changed = true;
            }
            if (status != null && !status.equals(category.getStatus())) {
                category.setStatus(status);
                changed = true;
            }
            if (changed) {
                Instant now = GroupViews.now();
                category.setRevision(category.getRevision() + 1);
                category.setUpdatedAt(now);
                bump(group, now);
                views.audit(group, "CATEGORY_UPDATED", userId, now).category(category).append();
            }
            return new CategoryChange(views.category(category), group.getRevision());
        });
    }

    // ---------------------------------------------------------------- helpers

    static void bump(ExpenseGroup group, Instant now) {
        group.setRevision(group.getRevision() + 1);
        group.setUpdatedAt(now);
    }

    static void deactivate(GroupMembership membership, String status, Instant now) {
        membership.assignRole(GroupMembership.MEMBER);
        membership.setStatus(status);
        membership.setLeftAt(now);
        membership.setRevision(membership.getRevision() + 1);
    }

    static void revokeLink(GroupInviteLink link, Instant now) {
        link.setStatus(GroupInviteLink.REVOKED);
        link.setRevokedAt(now);
        link.setRevision(link.getRevision() + 1);
    }

    static Pageable byId(Pageable pageable, Sort.Direction direction) {
        return PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by(direction, "id"));
    }

    private static String name(StrictBody body, String field, boolean required) {
        String raw = body.text(field, required);
        if (raw == null) return null;
        String trimmed = raw.strip();
        if (trimmed.isEmpty()) body.reject(field, "Name must not be blank");
        else if (trimmed.length() > 100) body.reject(field, "Name must be at most 100 characters");
        return trimmed;
    }

    private static String description(StrictBody body) {
        String raw = body.text("description", false);
        if (raw == null) return null;
        String trimmed = raw.strip();
        if (trimmed.length() > 500) body.reject("description", "Description must be at most 500 characters");
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** Same normalization as personal account names: SHA-256 of NFKC(stripped name) lowercased with Locale.ROOT. */
    static String nameKey(String name) {
        String normalized = Normalizer.normalize(name.strip(), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(normalized.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    static ApiException memberInactive() {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.MEMBER_INACTIVE, "This membership is not active");
    }

    static ApiException ownerTransferRequired() {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.OWNER_TRANSFER_REQUIRED,
                "Transfer ownership to another active member first");
    }

    private static ApiException categoryNameTaken() {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.GROUP_CATEGORY_NAME_TAKEN,
                "A category with this name already exists in the group");
    }

    record CreatePayload(String schema, String name, String description, String type, String currency) {}
}
