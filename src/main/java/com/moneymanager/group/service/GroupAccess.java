package com.moneymanager.group.service;

import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.group.entity.ExpenseGroup;
import com.moneymanager.group.entity.GroupMembership;
import com.moneymanager.group.repository.ExpenseGroupRepository;
import com.moneymanager.group.repository.GroupMembershipRepository;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.GroupIdentityRepository;
import com.moneymanager.user.repository.UserRepository;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Reusable group authorization and locking. Every group write follows the global order from the specification:
 * referenced users in ascending ID, then the group row, then memberships in ascending ID, then
 * categories/invitations/links. Callers pre-read IDs without locks, then lock, then re-check every rule.
 * Resources are always resolved together with their group, so a guessed ID from another group is "not found".
 */
@Component
public class GroupAccess {
    static final int MAX_WRITE_ATTEMPTS = 3;
    private static final Logger log = LoggerFactory.getLogger(GroupAccess.class);

    private final boolean membershipEnabled;
    private final boolean identityEnabled;
    private final UserRepository users;
    private final GroupIdentityRepository identities;
    private final ExpenseGroupRepository groups;
    private final GroupMembershipRepository memberships;
    private final TransactionTemplate writes;
    private final TransactionTemplate reads;

    public GroupAccess(@Value("${app.features.group-membership:false}") boolean membershipEnabled,
                       @Value("${app.features.group-identity:false}") boolean identityEnabled,
                       UserRepository users, GroupIdentityRepository identities, ExpenseGroupRepository groups,
                       GroupMembershipRepository memberships, PlatformTransactionManager transactionManager) {
        this.membershipEnabled = membershipEnabled;
        this.identityEnabled = identityEnabled;
        this.users = users;
        this.identities = identities;
        this.groups = groups;
        this.memberships = memberships;
        this.writes = new TransactionTemplate(transactionManager);
        this.writes.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.writes.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.reads = new TransactionTemplate(transactionManager);
        this.reads.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.reads.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.reads.setReadOnly(true);
    }

    /** Group membership needs both its own gate and the identity gate. */
    public boolean enabled() {
        return membershipEnabled && identityEnabled;
    }

    public void requireEnabled() {
        if (!enabled()) throw new ApiException(HttpStatus.CONFLICT, ErrorCode.FEATURE_DISABLED, "Groups are not enabled");
    }

    public void requireIdentity(Long userId) {
        if (!identities.existsById(userId))
            throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.GROUP_IDENTITY_REQUIRED, "Activate Groups first");
    }

    public <T> T read(Supplier<T> work) {
        return reads.execute(status -> work.get());
    }

    /**
     * Runs one write in a fresh READ_COMMITTED transaction. A deadlock/lock failure rolls everything back and the
     * whole write (including its pre-reads) is retried a bounded number of times; a uniqueness race that slips past the
     * locks is reported as an explicit conflict rather than success.
     */
    public <T> T write(Supplier<T> work) {
        for (int attempt = 1; ; attempt++) {
            try {
                return writes.execute(status -> work.get());
            } catch (PessimisticLockingFailureException lockFailure) {
                if (attempt >= MAX_WRITE_ATTEMPTS) throw conflict();
                log.info("Retrying group write after a lock failure attempt={}", attempt);
            } catch (DataIntegrityViolationException integrity) {
                throw conflict();
            }
        }
    }

    // ---- Unlocked access (reads and pre-reads) ----

    public record Access(ExpenseGroup group, GroupMembership membership) {}

    /** Caller must hold a membership row (any status); otherwise the group is indistinguishable from a missing one. */
    public Access access(Long groupId, Long userId) {
        ExpenseGroup group = groups.findById(groupId).orElseThrow(GroupAccess::groupNotFound);
        GroupMembership membership = memberships.findByGroupIdAndUserId(groupId, userId)
                .orElseThrow(GroupAccess::groupNotFound);
        return new Access(group, membership);
    }

    /** Full group data (member list, categories, full activity) is for active members only. */
    public Access activeAccess(Long groupId, Long userId) {
        Access access = access(groupId, userId);
        if (!access.membership().isActive()) throw permissionDenied("Only active members can view this");
        return access;
    }

    public Access managerAccess(Long groupId, Long userId) {
        Access access = access(groupId, userId);
        if (!access.membership().isManager()) throw permissionDenied("Only the owner or an admin can do this");
        return access;
    }

    public GroupMembership memberInGroup(Long groupId, Long membershipId) {
        return memberships.findByIdAndGroupId(membershipId, groupId).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, ErrorCode.GROUP_MEMBER_NOT_FOUND, "Group member not found"));
    }

    // ---- Locked access (inside write) ----

    public record Locked(User actor, ExpenseGroup group, Map<Long, GroupMembership> memberships) {
        public GroupMembership membership(Long id) {
            return memberships.get(id);
        }
    }

    /** Locks users ascending; must be the first lock taken by a group write. */
    public User lockUsers(Long actorUserId, Collection<Long> otherUserIds) {
        User actor = null;
        for (Long id : java.util.stream.Stream.concat(java.util.stream.Stream.of(actorUserId), otherUserIds.stream())
                .filter(Objects::nonNull).distinct().sorted().toList()) {
            User user = users.findByIdForUpdate(id).orElseThrow(() ->
                    new ApiException(HttpStatus.FORBIDDEN, ErrorCode.ACCESS_DENIED, "Access denied"));
            if (id.equals(actorUserId)) actor = user;
        }
        return actor;
    }

    /** After {@link #lockUsers}: locks the group row then the given memberships of that group, ascending. */
    public Locked lockGroup(User actor, Long groupId, Collection<Long> membershipIds) {
        ExpenseGroup group = groups.findByIdForUpdate(groupId).orElseThrow(GroupAccess::groupNotFound);
        Map<Long, GroupMembership> locked = new LinkedHashMap<>();
        List<Long> ids = membershipIds.stream().filter(Objects::nonNull).distinct().sorted().toList();
        if (!ids.isEmpty()) memberships.lockByGroupAndIds(groupId, ids).forEach(m -> locked.put(m.getId(), m));
        return new Locked(actor, group, locked);
    }

    public Optional<GroupMembership> lockMembershipOf(Long groupId, Long userId) {
        return memberships.lockByGroupAndUser(groupId, userId);
    }

    // ---- Rule checks (call under lock) ----

    public static void requireActiveMember(GroupMembership membership) {
        if (membership == null) throw groupNotFound();
        if (!membership.isActive()) throw permissionDenied("Only active members can do this");
    }

    public static void requireManager(GroupMembership membership) {
        requireActiveMember(membership);
        if (!membership.isManager()) throw permissionDenied("Only the owner or an admin can do this");
    }

    public static void requireOwner(GroupMembership membership) {
        requireActiveMember(membership);
        if (!membership.isOwner()) throw permissionDenied("Only the owner can do this");
    }

    public static void requireActiveGroup(ExpenseGroup group) {
        if (!group.isActive())
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.GROUP_ARCHIVED, "This group is archived");
    }

    public static void requireRevision(long actual, Long expected, String what) {
        if (expected == null || actual != expected)
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.REVISION_CONFLICT,
                    "The " + what + " changed. Reload and try again");
    }

    public static ApiException groupNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.GROUP_NOT_FOUND, "Group not found");
    }

    public static ApiException permissionDenied(String message) {
        return new ApiException(HttpStatus.FORBIDDEN, ErrorCode.GROUP_PERMISSION_DENIED, message);
    }

    private static ApiException conflict() {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.GROUP_WRITE_CONFLICT,
                "The group changed concurrently. Reload and try again");
    }
}
