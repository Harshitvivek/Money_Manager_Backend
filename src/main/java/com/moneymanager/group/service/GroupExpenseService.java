package com.moneymanager.group.service;

import static com.moneymanager.group.service.GroupAccess.requireActiveGroup;
import static com.moneymanager.group.service.GroupAccess.requireActiveMember;
import static com.moneymanager.group.service.GroupAccess.requireRevision;

import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.group.dto.GroupDtos.PageResponse;
import com.moneymanager.group.dto.GroupDtos.PersonRef;
import com.moneymanager.group.dto.GroupExpenseDtos.AllocationResponse;
import com.moneymanager.group.dto.GroupExpenseDtos.Balance;
import com.moneymanager.group.dto.GroupExpenseDtos.BalancesResponse;
import com.moneymanager.group.dto.GroupExpenseDtos.BusinessBalance;
import com.moneymanager.group.dto.GroupExpenseDtos.BusinessClaim;
import com.moneymanager.group.dto.GroupExpenseDtos.CategoryRef;
import com.moneymanager.group.dto.GroupExpenseDtos.ExpenseChangePreview;
import com.moneymanager.group.dto.GroupExpenseDtos.ExpensePreview;
import com.moneymanager.group.dto.GroupExpenseDtos.ExpenseRevisionResponse;
import com.moneymanager.group.dto.GroupExpenseDtos.ExpenseVersion;
import com.moneymanager.group.dto.GroupExpenseDtos.GroupExpenseResponse;
import com.moneymanager.group.dto.GroupExpenseDtos.GroupExpenseSummary;
import com.moneymanager.group.dto.GroupExpenseDtos.GroupWriteAck;
import com.moneymanager.group.dto.GroupExpenseDtos.MemberBalance;
import com.moneymanager.group.dto.GroupExpenseDtos.MemberRef;
import com.moneymanager.group.dto.GroupExpenseDtos.Obligation;
import com.moneymanager.group.dto.GroupExpenseDtos.ObligationChange;
import com.moneymanager.group.dto.GroupExpenseDtos.PositionEffect;
import com.moneymanager.group.dto.GroupExpenseDtos.PositionParty;
import com.moneymanager.group.dto.GroupExpenseDtos.PositionResponse;
import com.moneymanager.group.dto.GroupExpenseDtos.PreviewAllocation;
import com.moneymanager.group.dto.GroupExpenseDtos.Rounding;
import com.moneymanager.group.dto.StrictBody;
import com.moneymanager.group.entity.ExpenseGroup;
import com.moneymanager.group.entity.GroupBusinessEntity;
import com.moneymanager.group.entity.GroupCategory;
import com.moneymanager.group.entity.GroupExpense;
import com.moneymanager.group.entity.GroupExpenseAllocation;
import com.moneymanager.group.entity.GroupExpenseRevision;
import com.moneymanager.group.entity.GroupFinancialEvent;
import com.moneymanager.group.entity.GroupMembership;
import com.moneymanager.group.entity.GroupPosition;
import com.moneymanager.group.repository.GroupBusinessEntityRepository;
import com.moneymanager.group.repository.GroupBalanceReader;
import com.moneymanager.group.repository.GroupCategoryRepository;
import com.moneymanager.group.repository.GroupExpenseAllocationRepository;
import com.moneymanager.group.repository.GroupExpenseRepository;
import com.moneymanager.group.repository.GroupExpenseRevisionRepository;
import com.moneymanager.group.repository.GroupFinancialEventRepository;
import com.moneymanager.group.repository.GroupMembershipRepository;
import com.moneymanager.group.repository.GroupPositionRepository;
import com.moneymanager.group.service.GroupAccess.Access;
import com.moneymanager.group.service.GroupAccess.Locked;
import com.moneymanager.group.service.GroupSplit.Allocation;
import com.moneymanager.group.service.GroupSplit.Share;
import com.moneymanager.transaction.service.FinancialIdempotencyStore;
import com.moneymanager.transaction.service.FinancialIdempotencyStore.StoredResponse;
import com.moneymanager.user.entity.User;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * Group expenses. The signed-in author is always the payer. A SHARED expense (Chunk 10) stores an immutable revision
 * with exact allocations and appends one participant-to-payer obligation event per positive non-payer share on that
 * pair's canonical position. A BUSINESS expense (Chunk 11) has no split: it appends one BUSINESS_CLAIM event by which
 * the group's business entity owes the claimant (the author) the full amount. Only the active author may correct or
 * reverse an expense (Chunk 13): each change appends an immutable revision and, per affected pair or claim, one
 * adjustment event for the difference, so earlier events and any later settlements are never rewritten. Nothing here
 * touches a personal ledger.
 */
@Service
public class GroupExpenseService {
    public static final String CREATE_OPERATION = "GROUP_EXPENSE_CREATE";
    public static final String CORRECT_OPERATION = "GROUP_EXPENSE_CORRECT";
    public static final String REVERSE_OPERATION = "GROUP_EXPENSE_REVERSE";
    private static final String CREATE_SCHEMA = "group.expense.create.v1";
    private static final String BUSINESS_CREATE_SCHEMA = "group.business-expense.create.v1";
    private static final String CORRECT_SCHEMA = "group.expense.correct.v1";
    private static final String BUSINESS_CORRECT_SCHEMA = "group.business-expense.correct.v1";
    private static final String REVERSE_SCHEMA = "group.expense.reverse.v1";
    private static final String REPLACEMENT = "replacement.";
    static final String SHARED_EXPENSES = "SHARED_EXPENSES";
    static final String BUSINESS_EXPENSES = "BUSINESS_EXPENSES";
    static final String FULL = "FULL";
    static final String PERSONAL_SLICE = "PERSONAL_SLICE";
    private static final BigDecimal ZERO = new BigDecimal("0.00");

    private final boolean sharedExpensesEnabled;
    private final boolean businessExpensesEnabled;
    private final GroupAccess access;
    private final GroupViews views;
    private final GroupMembershipRepository memberships;
    private final GroupCategoryRepository categories;
    private final GroupExpenseRepository expenses;
    private final GroupExpenseRevisionRepository revisions;
    private final GroupExpenseAllocationRepository allocations;
    private final GroupPositionRepository positions;
    private final GroupFinancialEventRepository events;
    private final GroupBalanceReader balanceReader;
    private final GroupBusinessEntityRepository businessEntities;
    private final FinancialIdempotencyStore idempotency;
    private final ObjectProvider<GroupPositionChangeListener> listeners;
    private final ObjectProvider<GroupProjectionService> projections;

    public GroupExpenseService(@Value("${app.features.group-shared-expenses:false}") boolean sharedExpensesEnabled,
                               @Value("${app.features.group-business-expenses:false}") boolean businessExpensesEnabled,
                               GroupAccess access, GroupViews views, GroupMembershipRepository memberships,
                               GroupCategoryRepository categories, GroupExpenseRepository expenses,
                               GroupExpenseRevisionRepository revisions, GroupExpenseAllocationRepository allocations,
                               GroupPositionRepository positions, GroupFinancialEventRepository events,
                               GroupBalanceReader balanceReader,
                               GroupBusinessEntityRepository businessEntities, FinancialIdempotencyStore idempotency,
                               ObjectProvider<GroupPositionChangeListener> listeners,
                               ObjectProvider<GroupProjectionService> projections) {
        this.sharedExpensesEnabled = sharedExpensesEnabled;
        this.businessExpensesEnabled = businessExpensesEnabled;
        this.access = access;
        this.views = views;
        this.memberships = memberships;
        this.categories = categories;
        this.expenses = expenses;
        this.revisions = revisions;
        this.allocations = allocations;
        this.positions = positions;
        this.events = events;
        this.balanceReader = balanceReader;
        this.businessEntities = businessEntities;
        this.idempotency = idempotency;
        this.listeners = listeners;
        this.projections = projections;
    }

    /** Shared expense posting needs its own flag plus the membership and identity flags. */
    public boolean enabled() {
        return sharedExpensesEnabled && access.enabled();
    }

    /** Business expense posting needs its own flag plus the membership and identity flags. */
    public boolean businessEnabled() {
        return businessExpensesEnabled && access.enabled();
    }

    private void requireAnyEnabled() {
        if (!enabled() && !businessEnabled())
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.FEATURE_DISABLED, "Group expenses are not enabled");
    }

    private void requireEnabledFor(ExpenseGroup group) {
        if (isBusiness(group) ? !businessEnabled() : !enabled())
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.FEATURE_DISABLED, isBusiness(group)
                    ? "Business group expenses are not enabled" : "Shared group expenses are not enabled");
    }

    static boolean isBusiness(ExpenseGroup group) {
        return BUSINESS_EXPENSES.equals(group.getGroupType());
    }

    // ---------------------------------------------------------------- writes

    /** Authoritative preview. It takes no key, writes nothing and reserves or authorizes nothing. */
    public ExpensePreview preview(Long userId, Long groupId, JsonNode json) {
        requireAnyEnabled();
        Draft draft = parse(json);
        return access.read(() -> {
            Access caller = access.access(groupId, userId);
            GroupMembership me = caller.membership();
            requireActiveMember(me);
            ExpenseGroup group = caller.group();
            requirePostable(group, draft);
            requireClaimant(draft, me);
            Map<Long, GroupMembership> participants = new HashMap<>();
            readParticipants(groupId, draft).forEach(m -> participants.put(m.getId(), m));
            checkParticipants(draft, participants);
            GroupCategory category = draft.categoryId() == null ? null : checkCategory(
                    categories.findById(draft.categoryId()).filter(c -> groupId.equals(c.getGroupId())).orElse(null));
            CategoryRef categoryRef = category == null ? null : new CategoryRef(category.getId(), category.getName());
            Map<Long, Long> userOf = new HashMap<>();
            participants.values().forEach(m -> userOf.put(m.getId(), m.getUserId()));
            userOf.put(me.getId(), me.getUserId());
            GroupViews.People people = views.people(userOf.values());
            Function<Long, MemberRef> ref = id -> memberRef(id, people.of(userOf.get(id)));
            if (isBusiness(group)) {
                MemberRef claimant = ref.apply(me.getId());
                return new ExpensePreview(groupId, group.getRevision(), group.getCurrency(), draft.amount(),
                        draft.transactionDate(), draft.description(), categoryRef, null, claimant, null, List.of(),
                        null, List.of(), GroupExpense.BUSINESS, new BusinessClaim(
                                businessParty(group, businessEntity(groupId).getId()), me.getId(), claimant,
                                draft.amount()));
            }
            BigDecimal payerShare = ZERO;
            List<PreviewAllocation> items = new ArrayList<>();
            List<Obligation> obligations = new ArrayList<>();
            for (Allocation allocation : draft.split().allocations()) {
                items.add(new PreviewAllocation(allocation.membershipId(), people.of(userOf.get(allocation.membershipId())),
                        allocation.amount(), allocation.percentage(), allocation.baseAmount(), allocation.remainderAwarded()));
                if (allocation.membershipId().equals(me.getId())) payerShare = allocation.amount();
                else if (allocation.amount().signum() > 0)
                    obligations.add(new Obligation(ref.apply(allocation.membershipId()), ref.apply(me.getId()),
                            allocation.amount()));
            }
            return new ExpensePreview(groupId, group.getRevision(), group.getCurrency(), draft.amount(),
                    draft.transactionDate(), draft.description(), categoryRef,
                    draft.split().method(), ref.apply(me.getId()), payerShare, List.copyOf(items),
                    new Rounding("0.01", "LARGEST_REMAINDER_LOWEST_MEMBERSHIP_ID", draft.split().remainderPaise(),
                            GroupSplit.explanation(draft.split())),
                    List.copyOf(obligations), GroupExpense.SHARED, null);
        });
    }

    public com.moneymanager.group.dto.GroupProjectionDtos.DraftProjectionPreview previewPersonal(
            Long userId, Long groupId, JsonNode json) {
        Draft draft = parse(json);
        ExpensePreview preview = preview(userId, groupId, json);
        GroupProjectionService projectionService = projections.getIfAvailable();
        if (projectionService == null)
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.FEATURE_DISABLED, "Personal projections are not enabled");
        return projectionService.previewNewExpense(userId, preview, draft.privatePosting());
    }

    /**
     * Posts a shared or business expense atomically. Lock order: actor and participant users (ascending), idempotency
     * replay, group row, memberships (ascending), category, then the payer's pair positions (ascending) or the
     * claimant's business claim position, then appends.
     */
    public StoredResponse create(Long userId, Long groupId, String key, JsonNode json) {
        if (!enabled() && !businessEnabled() && !idempotency.hasRecord(userId, key)) requireAnyEnabled();
        FinancialIdempotencyStore.validateKey(key);
        Draft draft = parse(json);
        Object canonical = draft.split() == null ? businessPayload(groupId, draft) : payload(groupId, draft);
        String fingerprint = idempotency.fingerprint(draft.privatePosting() == null ? canonical
                : new ProjectedCreatePayload("group.expense.create.private.v1", canonical, draft.privatePosting()));
        // Unlocked pre-read of the referenced users. Membership user IDs are immutable, so the locked set stays valid.
        Optional<GroupMembership> mineRead = memberships.findByGroupIdAndUserId(groupId, userId);
        List<GroupMembership> participantsRead = readParticipants(groupId, draft);
        return access.write(() -> {
            User actor = access.lockUsers(userId, participantsRead.stream().map(GroupMembership::getUserId).toList());
            Optional<StoredResponse> replay = idempotency.replay(userId, key, CREATE_OPERATION, fingerprint);
            if (replay.isPresent()) return replay.get();
            requireAnyEnabled();
            if (mineRead.isEmpty()) throw GroupAccess.groupNotFound();
            Set<Long> lockIds = new LinkedHashSet<>();
            lockIds.add(mineRead.get().getId());
            participantsRead.forEach(m -> lockIds.add(m.getId()));
            Locked locked = access.lockGroup(actor, groupId, lockIds);
            GroupMembership me = locked.membership(mineRead.get().getId());
            requireActiveMember(me);
            ExpenseGroup group = locked.group();
            requirePostable(group, draft);
            requireClaimant(draft, me);
            checkParticipants(draft, locked.memberships());
            GroupCategory category = draft.categoryId() == null ? null
                    : checkCategory(categories.lockByIdAndGroup(draft.categoryId(), groupId).orElse(null));
            Instant now = GroupViews.now();
            boolean business = isBusiness(group);
            Long businessEntityId = business ? businessEntity(groupId).getId() : null;
            String kind = business ? GroupExpense.BUSINESS : GroupExpense.SHARED;
            String method = business ? null : draft.split().method();

            GroupExpense expense = new GroupExpense();
            expense.setGroupId(groupId);
            expense.setAuthorMembershipId(me.getId());
            expense.setStatus(GroupExpense.POSTED);
            expense.setRevision(0);
            expense.setAmount(draft.amount());
            expense.setTransactionDate(draft.transactionDate());
            expense.setDescription(draft.description());
            expense.setGroupCategoryId(category == null ? null : category.getId());
            expense.setSplitMethod(method);
            expense.setExpenseKind(kind);
            expense.setBusinessEntityId(businessEntityId);
            expense.setClaimantMembershipId(business ? me.getId() : null);
            expense.setCreatedAt(now);
            expense.setUpdatedAt(now);
            expenses.saveAndFlush(expense);

            GroupExpenseRevision revision = new GroupExpenseRevision();
            revision.setExpenseId(expense.getId());
            revision.setGroupId(groupId);
            revision.setRevision(0);
            revision.setChangeKind(GroupExpenseRevision.CREATED);
            revision.setStatus(GroupExpense.POSTED);
            revision.setAuthorMembershipId(me.getId());
            revision.setActorMembershipId(me.getId());
            revision.setAmount(draft.amount());
            revision.setTransactionDate(draft.transactionDate());
            revision.setDescription(draft.description());
            revision.setGroupCategoryId(expense.getGroupCategoryId());
            revision.setCategoryName(category == null ? null : category.getName());
            revision.setSplitMethod(method);
            revision.setExpenseKind(kind);
            revision.setBusinessEntityId(businessEntityId);
            revision.setClaimantMembershipId(expense.getClaimantMembershipId());
            revision.setCreatedAt(now);
            revisions.saveAndFlush(revision);

            List<Long> touched;
            if (business) {
                touched = List.of(appendClaimEvent(groupId, businessEntityId, me.getId(), expense.getId(), 0,
                        draft.amount(), now));
            } else {
                List<GroupExpenseAllocation> saved = allocationRows(expense.getId(), groupId, 0, draft.split());
                allocations.saveAllAndFlush(saved);
                touched = appendShareEvents(groupId, me.getId(), expense.getId(), 0, saved, now);
            }
            notifyPositions(groupId, expense.getId(), 0, GroupExpenseRevision.CREATED, touched);
            GroupProjectionService projectionService = projections.getIfAvailable();
            if (projectionService != null) {
                projectionService.recordExpenseRevision(groupId, expense.getId(), 0);
                if (draft.privatePosting() != null)
                    projectionService.linkExpenseInGroupTransaction(userId, expense, revision,
                            draft.privatePosting(), false);
            }

            return idempotency.record(actor, key, CREATE_OPERATION, fingerprint, HttpStatus.CREATED.value(),
                    ApiResponse.success(new GroupWriteAck(revision.getId(), "GROUP_EXPENSE", expense.getId(), 0, null)),
                    now);
        });
    }

    /** The business entity owes the claimant the full amount, on their (business, employee) claim position. */
    private Long appendClaimEvent(Long groupId, Long businessEntityId, Long claimant, Long expenseId,
                                  long expenseRevision, BigDecimal amount, Instant now) {
        GroupPosition position = advance(lockedClaim(groupId, businessEntityId, claimant, now), now);
        events.saveAndFlush(claimEvent(position, GroupFinancialEvent.BUSINESS_CLAIM, expenseId, expenseRevision,
                businessEntityId, null, claimant, amount, now));
        return position.getId();
    }

    private GroupPosition lockedClaim(Long groupId, Long businessEntityId, Long claimant, Instant now) {
        return positions.lockClaim(groupId, businessEntityId, claimant).orElseGet(() -> {
            GroupPosition created = new GroupPosition();
            created.setGroupId(groupId);
            created.setKind(GroupPosition.BUSINESS_CLAIM);
            created.setBusinessEntityId(businessEntityId);
            created.setEmployeeMembershipId(claimant);
            created.setRevision(0);
            created.setCreatedAt(now);
            return created;
        });
    }

    private GroupPosition advance(GroupPosition position, Instant now) {
        position.setRevision(position.getRevision() + 1);
        position.setUpdatedAt(now);
        return positions.saveAndFlush(position);
    }

    private static GroupFinancialEvent claimEvent(GroupPosition position, String type, Long expenseId,
                                                  long expenseRevision, Long businessEntityId, Long debtor,
                                                  Long creditor, BigDecimal amount, Instant now) {
        GroupFinancialEvent event = new GroupFinancialEvent();
        event.setGroupId(position.getGroupId());
        event.setPositionId(position.getId());
        event.setPositionRevision(position.getRevision());
        event.setEventType(type);
        event.setExpenseId(expenseId);
        event.setExpenseRevision(expenseRevision);
        event.setBusinessEntityId(businessEntityId);
        event.setDebtorMembershipId(debtor);
        event.setCreditorMembershipId(creditor);
        event.setAmount(amount);
        event.setCreatedAt(now);
        return event;
    }

    /**
     * One event per positive non-payer share: that participant owes the payer the share, on their pair position.
     * Returns the affected position IDs ascending.
     */
    private List<Long> appendShareEvents(Long groupId, Long payer, Long expenseId, long expenseRevision,
                                         List<GroupExpenseAllocation> rows, Instant now) {
        List<GroupExpenseAllocation> owing = rows.stream()
                .filter(row -> row.getAmount().signum() > 0 && !row.getMembershipId().equals(payer))
                .sorted(Comparator.comparing(GroupExpenseAllocation::getMembershipId)).toList();
        if (owing.isEmpty()) return List.of();
        Map<Long, GroupPosition> byOther = lockedPairs(groupId, payer,
                owing.stream().map(GroupExpenseAllocation::getMembershipId).toList(), now);
        List<Long> touched = new ArrayList<>();
        for (GroupExpenseAllocation row : owing) {
            Long debtor = row.getMembershipId();
            GroupPosition position = advance(byOther.get(debtor), now);
            GroupFinancialEvent event = claimEvent(position, GroupFinancialEvent.EXPENSE_SHARE, expenseId,
                    expenseRevision, null, debtor, payer, row.getAmount(), now);
            event.setAllocationId(row.getId());
            events.saveAndFlush(event);
            touched.add(position.getId());
        }
        return touched.stream().sorted().toList();
    }

    /** Locks the payer's existing pairs with {@code others} (ascending ID) and prepares unsaved ones for the rest. */
    private Map<Long, GroupPosition> lockedPairs(Long groupId, Long payer, Collection<Long> others, Instant now) {
        Map<Long, GroupPosition> byOther = new HashMap<>();
        for (GroupPosition position : positions.lockPayerPairs(groupId, GroupPosition.SHARED_PAIR, payer, others))
            byOther.put(position.getLowerMembershipId().equals(payer)
                    ? position.getHigherMembershipId() : position.getLowerMembershipId(), position);
        for (Long other : others) {
            byOther.computeIfAbsent(other, debtor -> {
                GroupPosition position = new GroupPosition();
                position.setGroupId(groupId);
                position.setKind(GroupPosition.SHARED_PAIR);
                position.setLowerMembershipId(Math.min(debtor, payer));
                position.setHigherMembershipId(Math.max(debtor, payer));
                position.setRevision(0);
                position.setCreatedAt(now);
                return position;
            });
        }
        return byOther;
    }

    /**
     * Appends one adjustment event per nonzero difference (see {@link #differences}). A positive difference keeps the
     * original direction (participant owes payer, business owes claimant); a negative one is recorded in the reverse
     * direction for its absolute value. Positions are locked ascending; returns the affected position IDs ascending.
     */
    private List<Long> appendAdjustments(GroupExpense expense, long expenseRevision, Map<Long, BigDecimal> differences,
                                         Instant now) {
        if (differences.isEmpty()) return List.of();
        Long groupId = expense.getGroupId();
        Long payer = expense.getAuthorMembershipId();
        if (GroupExpense.BUSINESS.equals(expense.getExpenseKind())) {
            BigDecimal difference = differences.get(payer);
            Long entity = expense.getBusinessEntityId();
            GroupPosition position = advance(lockedClaim(groupId, entity, payer, now), now);
            boolean businessOwes = difference.signum() > 0;
            events.saveAndFlush(claimEvent(position, GroupFinancialEvent.CLAIM_ADJUSTMENT, expense.getId(),
                    expenseRevision, entity, businessOwes ? null : payer, businessOwes ? payer : null,
                    difference.abs(), now));
            return List.of(position.getId());
        }
        Map<Long, GroupPosition> byOther = lockedPairs(groupId, payer, differences.keySet(), now);
        List<Long> touched = new ArrayList<>();
        for (Map.Entry<Long, BigDecimal> entry : differences.entrySet()) {
            Long other = entry.getKey();
            boolean otherOwes = entry.getValue().signum() > 0;
            GroupPosition position = advance(byOther.get(other), now);
            events.saveAndFlush(claimEvent(position, GroupFinancialEvent.SHARE_ADJUSTMENT, expense.getId(),
                    expenseRevision, null, otherOwes ? other : payer, otherOwes ? payer : other,
                    entry.getValue().abs(), now));
            touched.add(position.getId());
        }
        return touched.stream().sorted().toList();
    }

    private void notifyPositions(Long groupId, Long expenseId, long expenseRevision, String cause, List<Long> touched) {
        if (touched.isEmpty()) return;
        GroupPositionChangeListener.PositionChange change = new GroupPositionChangeListener.PositionChange(groupId,
                expenseId, expenseRevision, cause, touched.stream().sorted().toList());
        listeners.orderedStream().forEach(listener -> listener.onPositionsChanged(change));
    }

    private static List<GroupExpenseAllocation> allocationRows(Long expenseId, Long groupId, long revision,
                                                               GroupSplit.Result split) {
        List<GroupExpenseAllocation> rows = new ArrayList<>();
        for (Allocation allocation : split.allocations())
            rows.add(allocationRow(expenseId, groupId, revision, allocation.membershipId(), allocation.amount(),
                    allocation.percentage()));
        return rows;
    }

    private static GroupExpenseAllocation allocationRow(Long expenseId, Long groupId, long revision, Long membershipId,
                                                        BigDecimal amount, BigDecimal percentage) {
        GroupExpenseAllocation row = new GroupExpenseAllocation();
        row.setExpenseId(expenseId);
        row.setGroupId(groupId);
        row.setRevision(revision);
        row.setMembershipId(membershipId);
        row.setAmount(amount);
        row.setPercentage(percentage);
        return row;
    }

    // ---------------------------------------------------------------- corrections and reversals

    /** A validated correction (replacement non-null) or reversal against the current revision. */
    private record Plan(GroupExpenseRevision current, List<GroupExpenseAllocation> currentRows, Draft replacement,
                        GroupCategory category, Map<Long, BigDecimal> differences) {}

    /** Keyless before/after preview of a correction; same validation as the write, reason optional. */
    public ExpenseChangePreview previewCorrection(Long userId, Long groupId, Long expenseId, JsonNode json) {
        return previewChange(userId, groupId, expenseId, parseChange(json, true, false));
    }

    /** Keyless before/after preview of a reversal; same validation as the write, reason optional. */
    public ExpenseChangePreview previewReversal(Long userId, Long groupId, Long expenseId, JsonNode json) {
        return previewChange(userId, groupId, expenseId, parseChange(json, false, false));
    }

    private ExpenseChangePreview previewChange(Long userId, Long groupId, Long expenseId, Change change) {
        requireAnyEnabled();
        return access.read(() -> {
            Access caller = access.access(groupId, userId);
            GroupMembership me = caller.membership();
            ExpenseGroup group = caller.group();
            GroupExpense expense = expenses.findByIdAndGroupId(expenseId, groupId)
                    .orElseThrow(GroupExpenseService::expenseNotFound);
            requireAuthor(me, expense);
            Map<Long, GroupMembership> members = new HashMap<>();
            readChangeParticipants(groupId, expense, change).forEach(m -> members.put(m.getId(), m));
            Plan plan = plan(group, me, expense, change, members,
                    id -> categories.findById(id).filter(c -> groupId.equals(c.getGroupId())));
            return changePreview(group, expense, change, plan);
        });
    }

    /** Correction by the active author: appends a CORRECTED revision, its allocations and adjustment events. */
    public StoredResponse correct(Long userId, Long groupId, Long expenseId, String key, JsonNode json) {
        if (!enabled() && !businessEnabled() && !idempotency.hasRecord(userId, key)) requireAnyEnabled();
        FinancialIdempotencyStore.validateKey(key);
        Change change = parseChange(json, true, true);
        Object canonical = correctionPayload(groupId, expenseId, change);
        String fingerprint = idempotency.fingerprint(change.privatePosting() == null ? canonical
                : new ProjectedCreatePayload("group.expense.correct.private.v1", canonical, change.privatePosting()));
        return change(userId, groupId, expenseId, key, CORRECT_OPERATION, fingerprint, change);
    }

    /** Reversal by the active author: appends a REVERSED revision and the events that cancel the expense's obligations. */
    public StoredResponse reverse(Long userId, Long groupId, Long expenseId, String key, JsonNode json) {
        if (!enabled() && !businessEnabled() && !idempotency.hasRecord(userId, key)) requireAnyEnabled();
        FinancialIdempotencyStore.validateKey(key);
        Change change = parseChange(json, false, true);
        Object canonical = new ReversePayload(REVERSE_SCHEMA, groupId, expenseId, change.expectedGroupRevision(),
                change.expectedRevision(), change.reason());
        String fingerprint = idempotency.fingerprint(change.privatePosting() == null ? canonical
                : new ProjectedCreatePayload("group.expense.reverse.private.v1", canonical, change.privatePosting()));
        return change(userId, groupId, expenseId, key, REVERSE_OPERATION, fingerprint, change);
    }

    /**
     * Lock order: actor and every old/new participant user (ascending), idempotency replay, group row, memberships
     * (ascending), the replacement category, the expense head, then the affected positions (ascending), then appends.
     * The unlocked pre-read of the current participants must still describe the locked head, otherwise the request is
     * stale and is rejected with REVISION_CONFLICT rather than locking a newly discovered user under the group lock.
     */
    private StoredResponse change(Long userId, Long groupId, Long expenseId, String key, String operation,
                                  String fingerprint, Change change) {
        Optional<GroupMembership> mineRead = memberships.findByGroupIdAndUserId(groupId, userId);
        Optional<GroupExpense> expenseRead = expenses.findByIdAndGroupId(expenseId, groupId);
        List<GroupMembership> participantsRead = expenseRead
                .map(expense -> readChangeParticipants(groupId, expense, change)).orElse(List.of());
        return access.write(() -> {
            User actor = access.lockUsers(userId, participantsRead.stream().map(GroupMembership::getUserId).toList());
            Optional<StoredResponse> replay = idempotency.replay(userId, key, operation, fingerprint);
            if (replay.isPresent()) return replay.get();
            requireAnyEnabled();
            if (mineRead.isEmpty()) throw GroupAccess.groupNotFound();
            Set<Long> lockIds = new LinkedHashSet<>();
            lockIds.add(mineRead.get().getId());
            participantsRead.forEach(m -> lockIds.add(m.getId()));
            Locked locked = access.lockGroup(actor, groupId, lockIds);
            GroupMembership me = locked.membership(mineRead.get().getId());
            Draft replacement = change.replacement();
            Optional<GroupCategory> category = replacement == null || replacement.categoryId() == null
                    ? Optional.empty() : categories.lockByIdAndGroup(replacement.categoryId(), groupId);
            GroupExpense expense = expenses.lockByIdAndGroupId(expenseId, groupId)
                    .orElseThrow(GroupExpenseService::expenseNotFound);
            requireAuthor(me, expense);
            if (expenseRead.isEmpty() || expenseRead.get().getRevision() != expense.getRevision())
                requireRevision(expense.getRevision(), null, "expense");
            Plan plan = plan(locked.group(), me, expense, change, locked.memberships(), id -> category);
            Instant now = GroupViews.now();
            long next = expense.getRevision() + 1;
            boolean reversal = replacement == null;
            GroupExpenseRevision current = plan.current();

            expense.setRevision(next);
            expense.setUpdatedAt(now);
            if (reversal) {
                expense.setStatus(GroupExpense.REVERSED);
            } else {
                expense.setAmount(replacement.amount());
                expense.setTransactionDate(replacement.transactionDate());
                expense.setDescription(replacement.description());
                expense.setGroupCategoryId(replacement.categoryId());
                expense.setSplitMethod(replacement.split() == null ? null : replacement.split().method());
            }
            expenses.saveAndFlush(expense);

            GroupExpenseRevision revision = new GroupExpenseRevision();
            revision.setExpenseId(expenseId);
            revision.setGroupId(groupId);
            revision.setRevision(next);
            revision.setChangeKind(reversal ? GroupExpenseRevision.REVERSED : GroupExpenseRevision.CORRECTED);
            revision.setStatus(expense.getStatus());
            revision.setAuthorMembershipId(expense.getAuthorMembershipId());
            revision.setActorMembershipId(me.getId());
            revision.setAmount(expense.getAmount());
            revision.setTransactionDate(expense.getTransactionDate());
            revision.setDescription(expense.getDescription());
            revision.setGroupCategoryId(expense.getGroupCategoryId());
            // A reversal keeps the reversed version's category snapshot; a correction snapshots the current name.
            revision.setCategoryName(reversal ? current.getCategoryName()
                    : plan.category() == null ? null : plan.category().getName());
            revision.setSplitMethod(expense.getSplitMethod());
            revision.setExpenseKind(expense.getExpenseKind());
            revision.setBusinessEntityId(expense.getBusinessEntityId());
            revision.setClaimantMembershipId(expense.getClaimantMembershipId());
            revision.setReason(change.reason());
            revision.setCreatedAt(now);
            revisions.saveAndFlush(revision);

            // A reversal snapshots the allocations it reversed so the REVERSED version stays self-describing.
            List<GroupExpenseAllocation> rows = reversal
                    ? plan.currentRows().stream().map(row -> allocationRow(expenseId, groupId, next,
                            row.getMembershipId(), row.getAmount(), row.getPercentage())).toList()
                    : replacement.split() == null ? List.of() : allocationRows(expenseId, groupId, next, replacement.split());
            if (!rows.isEmpty()) allocations.saveAllAndFlush(new ArrayList<>(rows));

            List<Long> touched = appendAdjustments(expense, next, plan.differences(), now);
            notifyPositions(groupId, expenseId, next, revision.getChangeKind(), touched);
            GroupProjectionService projectionService = projections.getIfAvailable();
            if (projectionService != null) {
                projectionService.recordExpenseRevision(groupId, expenseId, next);
                projectionService.linkExpenseInGroupTransaction(userId, expense, revision,
                        change.privatePosting(), reversal);
            }
            return idempotency.record(actor, key, operation, fingerprint, HttpStatus.OK.value(),
                    ApiResponse.success(new GroupWriteAck(revision.getId(), "GROUP_EXPENSE", expenseId, next, null)),
                    now);
        });
    }

    /**
     * Shared rule checks for a correction/reversal and its preview (the write calls it under lock). Gates, archive,
     * group and expense revisions, status, participants (active, or already in the current version), the category
     * (the current one may stay even if it was since deactivated) and that a correction changes something.
     */
    private Plan plan(ExpenseGroup group, GroupMembership me, GroupExpense expense, Change change,
                      Map<Long, GroupMembership> members, Function<Long, Optional<GroupCategory>> loadCategory) {
        requireAuthor(me, expense);
        requireEnabledFor(group);
        Draft replacement = change.replacement();
        if (replacement != null) requireShape(group, replacement, REPLACEMENT);
        requireActiveGroup(group);
        requireRevision(group.getRevision(), change.expectedGroupRevision(), "group");
        requireRevision(expense.getRevision(), change.expectedRevision(), "expense");
        if (GroupExpense.REVERSED.equals(expense.getStatus()))
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.GROUP_EXPENSE_REVERSED,
                    "This expense is already reversed");
        GroupExpenseRevision current = revisions.findByExpenseIdAndRevision(expense.getId(), expense.getRevision())
                .orElseThrow(() -> new IllegalStateException("Missing current expense revision"));
        List<GroupExpenseAllocation> rows = allocations
                .findByExpenseIdAndRevisionOrderByMembershipIdAsc(expense.getId(), expense.getRevision());
        GroupCategory category = null;
        if (replacement != null) {
            Set<Long> historical = rows.stream().map(GroupExpenseAllocation::getMembershipId).collect(Collectors.toSet());
            checkCorrectionParticipants(replacement, members, historical);
            if (replacement.categoryId() != null) {
                category = loadCategory.apply(replacement.categoryId()).orElse(null);
                if (category == null || !replacement.categoryId().equals(current.getGroupCategoryId()))
                    checkCategory(category);
            }
            if (unchanged(current, rows, replacement))
                throw validation("replacement", "The replacement does not change this expense");
        }
        return new Plan(current, rows, replacement, category, differences(expense, replacement));
    }

    /**
     * New minus current obligation of this expense, per counterpart: for a shared expense keyed by the participant
     * (positive means they owe the payer more), for a business expense keyed by the claimant (positive means the
     * business owes them more). The current obligation is the sum of the expense's own events, so earlier corrections
     * are included. Zero differences are dropped; keys are ascending.
     */
    private Map<Long, BigDecimal> differences(GroupExpense expense, Draft replacement) {
        Long payer = expense.getAuthorMembershipId();
        boolean business = GroupExpense.BUSINESS.equals(expense.getExpenseKind());
        Map<Long, BigDecimal> result = new TreeMap<>();
        for (GroupFinancialEvent event : events.findByExpenseIdOrderByIdAsc(expense.getId())) {
            if (business) {
                boolean businessOwed = event.getDebtorMembershipId() == null;
                result.merge(payer, businessOwed ? event.getAmount().negate() : event.getAmount(), BigDecimal::add);
            } else {
                boolean payerOwes = payer.equals(event.getDebtorMembershipId());
                Long other = payerOwes ? event.getCreditorMembershipId() : event.getDebtorMembershipId();
                result.merge(other, payerOwes ? event.getAmount() : event.getAmount().negate(), BigDecimal::add);
            }
        }
        if (replacement != null) {
            if (business) result.merge(payer, replacement.amount(), BigDecimal::add);
            else for (Allocation allocation : replacement.split().allocations())
                if (!allocation.membershipId().equals(payer) && allocation.amount().signum() > 0)
                    result.merge(allocation.membershipId(), allocation.amount(), BigDecimal::add);
        }
        result.values().removeIf(value -> value.signum() == 0);
        return result;
    }

    private static boolean unchanged(GroupExpenseRevision current, List<GroupExpenseAllocation> rows, Draft draft) {
        if (current.getAmount().compareTo(draft.amount()) != 0
                || !current.getTransactionDate().equals(draft.transactionDate())
                || !current.getDescription().equals(draft.description())
                || !Objects.equals(current.getGroupCategoryId(), draft.categoryId())) return false;
        if (draft.split() == null) return true;
        if (!draft.split().method().equals(current.getSplitMethod()) || rows.size() != draft.split().allocations().size())
            return false;
        Map<Long, GroupExpenseAllocation> byMember = rows.stream()
                .collect(Collectors.toMap(GroupExpenseAllocation::getMembershipId, row -> row));
        for (Allocation allocation : draft.split().allocations()) {
            GroupExpenseAllocation row = byMember.get(allocation.membershipId());
            if (row == null || row.getAmount().compareTo(allocation.amount()) != 0
                    || !sameDecimal(row.getPercentage(), allocation.percentage())) return false;
        }
        return true;
    }

    private static boolean sameDecimal(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    /**
     * Only the expense's author may change it, and only while an active member. Someone who cannot see the expense at
     * all gets the same 404 as for a missing one.
     */
    private void requireAuthor(GroupMembership me, GroupExpense expense) {
        if (me == null) throw GroupAccess.groupNotFound();
        if (!visibleInFull(me, expense) && !allocations.existsByExpenseIdAndMembershipId(expense.getId(), me.getId()))
            throw expenseNotFound();
        requireActiveMember(me);
        if (!me.getId().equals(expense.getAuthorMembershipId()))
            throw GroupAccess.permissionDenied("Only the author of this expense can correct or reverse it");
    }

    /** Current participants plus the replacement's, limited to this group (membership user IDs are immutable). */
    private List<GroupMembership> readChangeParticipants(Long groupId, GroupExpense expense, Change change) {
        Set<Long> ids = new LinkedHashSet<>();
        allocations.findByExpenseIdAndRevisionOrderByMembershipIdAsc(expense.getId(), expense.getRevision())
                .forEach(row -> ids.add(row.getMembershipId()));
        Draft replacement = change.replacement();
        if (replacement != null && replacement.split() != null)
            replacement.split().allocations().forEach(a -> ids.add(a.membershipId()));
        if (ids.isEmpty()) return List.of();
        return memberships.findAllById(ids).stream().filter(m -> groupId.equals(m.getGroupId())).toList();
    }

    private static void checkCorrectionParticipants(Draft draft, Map<Long, GroupMembership> members, Set<Long> historical) {
        if (draft.split() == null) return;
        for (Allocation allocation : draft.split().allocations()) {
            GroupMembership member = members.get(allocation.membershipId());
            if (member == null)
                throw new ApiException(HttpStatus.NOT_FOUND, ErrorCode.GROUP_MEMBER_NOT_FOUND, "Group member not found",
                        Map.of("replacement.split.participants", "Every participant must be a member of this group"));
            if (!member.isActive() && !historical.contains(member.getId()))
                throw new ApiException(HttpStatus.CONFLICT, ErrorCode.MEMBER_INACTIVE,
                        "A former member can stay in a corrected expense only if they were already part of it",
                        Map.of("replacement.split.participants", "Participant " + member.getId()
                                + " is no longer an active member"));
        }
    }

    private ExpenseChangePreview changePreview(ExpenseGroup group, GroupExpense expense, Change change, Plan plan) {
        Long payer = expense.getAuthorMembershipId();
        Draft replacement = plan.replacement();
        boolean business = GroupExpense.BUSINESS.equals(expense.getExpenseKind());
        Set<Long> ids = new LinkedHashSet<>();
        ids.add(payer);
        plan.currentRows().forEach(row -> ids.add(row.getMembershipId()));
        ids.addAll(plan.differences().keySet());
        if (replacement != null && replacement.split() != null)
            replacement.split().allocations().forEach(a -> ids.add(a.membershipId()));
        Directory directory = directory(ids);
        PositionParty businessParty = business ? businessParty(group, expense.getBusinessEntityId()) : null;

        ExpenseVersion before = version(plan.current(), plan.currentRows(), true, null, directory, group);
        ExpenseVersion after = null;
        Rounding rounding = null;
        if (replacement != null) {
            List<AllocationResponse> items = replacement.split() == null ? List.of()
                    : replacement.split().allocations().stream().map(a -> new AllocationResponse(a.membershipId(),
                    directory.person(a.membershipId()), a.amount(), a.percentage())).toList();
            CategoryRef category = plan.category() == null ? null
                    : new CategoryRef(plan.category().getId(), plan.category().getName());
            after = new ExpenseVersion(expense.getRevision() + 1, GroupExpense.POSTED, replacement.amount(),
                    replacement.transactionDate(), replacement.description(), category,
                    replacement.split() == null ? null : replacement.split().method(), items,
                    business ? new BusinessClaim(businessParty, payer, directory.ref(payer), replacement.amount()) : null);
            if (replacement.split() != null)
                rounding = new Rounding("0.01", "LARGEST_REMAINDER_LOWEST_MEMBERSHIP_ID",
                        replacement.split().remainderPaise(), GroupSplit.explanation(replacement.split()));
        }

        Ledger ledger = ledger(group.getId());
        Map<Long, GroupPosition> existing = new HashMap<>();
        ledger.positions().values().forEach(p -> {
            if (business && GroupPosition.BUSINESS_CLAIM.equals(p.getKind())
                    && Objects.equals(p.getBusinessEntityId(), expense.getBusinessEntityId()))
                existing.put(p.getEmployeeMembershipId(), p);
            else if (!business && GroupPosition.SHARED_PAIR.equals(p.getKind())
                    && (payer.equals(p.getLowerMembershipId()) || payer.equals(p.getHigherMembershipId())))
                existing.put(payer.equals(p.getLowerMembershipId()) ? p.getHigherMembershipId() : p.getLowerMembershipId(), p);
        });
        List<ObligationChange> adjustments = new ArrayList<>();
        List<PositionEffect> effects = new ArrayList<>();
        for (Map.Entry<Long, BigDecimal> entry : plan.differences().entrySet()) {
            Long other = entry.getKey();
            BigDecimal difference = entry.getValue();
            GroupPosition position = existing.get(other);
            Long positionId = position == null ? null : position.getId();
            PositionParty first;
            PositionParty second;
            BigDecimal signedDelta;
            PositionParty debtor;
            PositionParty creditor;
            if (business) {
                first = businessParty;
                second = directory.party(other);
                signedDelta = difference;
                debtor = difference.signum() > 0 ? businessParty : second;
                creditor = difference.signum() > 0 ? second : businessParty;
            } else {
                first = directory.party(Math.min(other, payer));
                second = directory.party(Math.max(other, payer));
                signedDelta = other < payer ? difference : difference.negate();
                debtor = directory.party(difference.signum() > 0 ? other : payer);
                creditor = directory.party(difference.signum() > 0 ? payer : other);
            }
            adjustments.add(new ObligationChange(null, business ? GroupFinancialEvent.CLAIM_ADJUSTMENT
                    : GroupFinancialEvent.SHARE_ADJUSTMENT, positionId, debtor, creditor, difference.abs()));
            BigDecimal beforeSigned = positionId == null ? BigDecimal.ZERO
                    : ledger.signed().getOrDefault(positionId, BigDecimal.ZERO);
            effects.add(new PositionEffect(positionId, business ? GroupPosition.BUSINESS_CLAIM : GroupPosition.SHARED_PAIR,
                    List.of(first, second), balance(first, second, beforeSigned),
                    balance(first, second, beforeSigned.add(signedDelta))));
        }
        return new ExpenseChangePreview(group.getId(), group.getRevision(), group.getCurrency(), expense.getId(),
                expense.getRevision(), replacement == null ? GroupExpenseRevision.REVERSED : GroupExpenseRevision.CORRECTED,
                expense.getExpenseKind(), before, after, rounding, List.copyOf(adjustments), List.copyOf(effects));
    }

    /** Positive {@code signed} means {@code first} owes {@code second}. */
    private static Balance balance(PositionParty first, PositionParty second, BigDecimal signed) {
        BigDecimal amount = signed.setScale(2);
        if (amount.signum() == 0) return new Balance(null, null, amount);
        return amount.signum() > 0 ? new Balance(first, second, amount) : new Balance(second, first, amount.negate());
    }

    /** {@code full} false gives the personal slice for {@code viewer}. */
    private ExpenseVersion version(GroupExpenseRevision revision, List<GroupExpenseAllocation> rows, boolean full,
                                   Long viewer, Directory directory, ExpenseGroup group) {
        boolean business = GroupExpense.BUSINESS.equals(revision.getExpenseKind());
        List<AllocationResponse> items = rows.stream().filter(row -> full || row.getMembershipId().equals(viewer))
                .map(row -> new AllocationResponse(row.getMembershipId(), directory.person(row.getMembershipId()),
                        row.getAmount(), full ? row.getPercentage() : null)).toList();
        BusinessClaim claim = business && full ? new BusinessClaim(businessParty(group, revision.getBusinessEntityId()),
                revision.getClaimantMembershipId(), directory.ref(revision.getClaimantMembershipId()),
                revision.getAmount()) : null;
        return new ExpenseVersion(revision.getRevision(), revision.getStatus(), full ? revision.getAmount() : null,
                revision.getTransactionDate(), revision.getDescription(), category(revision),
                full ? revision.getSplitMethod() : null, items, claim);
    }

    /**
     * Revision history, newest first, with each revision's actor, reason and appended obligation events. Visibility
     * follows {@link #get}: an active member or the author sees every version in full; a former participant sees each
     * version's own allocation (empty if they were removed from it) and only the events they are party to, so a
     * participant dropped by a correction still sees the obligation it reversed.
     */
    public PageResponse<ExpenseRevisionResponse> revisions(Long userId, Long groupId, Long expenseId, Pageable pageable) {
        return access.read(() -> {
            Access caller = access.access(groupId, userId);
            GroupMembership me = caller.membership();
            GroupExpense expense = expenses.findByIdAndGroupId(expenseId, groupId)
                    .orElseThrow(GroupExpenseService::expenseNotFound);
            boolean full = visibleInFull(me, expense);
            if (!full && !allocations.existsByExpenseIdAndMembershipId(expenseId, me.getId())) throw expenseNotFound();
            Page<GroupExpenseRevision> page = revisions.findByExpenseIdOrderByRevisionDesc(expenseId,
                    PageRequest.of(pageable.getPageNumber(), pageable.getPageSize()));
            List<Long> numbers = page.getContent().stream().map(GroupExpenseRevision::getRevision).toList();
            Map<Long, List<GroupExpenseAllocation>> rowsOf = numbers.isEmpty() ? Map.of()
                    : allocations.findByExpenseIdAndRevisionInOrderByRevisionAscMembershipIdAsc(expenseId, numbers)
                    .stream().collect(Collectors.groupingBy(GroupExpenseAllocation::getRevision));
            Map<Long, List<GroupFinancialEvent>> eventsOf = numbers.isEmpty() ? Map.of()
                    : events.forExpenseRevisions(expenseId, numbers, full ? null : me.getId()).stream()
                    .collect(Collectors.groupingBy(GroupFinancialEvent::getExpenseRevision));
            Set<Long> ids = new LinkedHashSet<>();
            page.getContent().forEach(r -> {
                ids.add(r.getActorMembershipId());
                ids.add(r.getAuthorMembershipId());
            });
            rowsOf.values().forEach(list -> list.forEach(row -> ids.add(row.getMembershipId())));
            eventsOf.values().forEach(list -> list.forEach(e -> {
                if (e.getDebtorMembershipId() != null) ids.add(e.getDebtorMembershipId());
                if (e.getCreditorMembershipId() != null) ids.add(e.getCreditorMembershipId());
            }));
            Directory directory = directory(ids);
            ExpenseGroup group = caller.group();
            return PageResponse.of(page, r -> new ExpenseRevisionResponse(r.getId(), r.getRevision(),
                    r.getChangeKind(), r.getStatus(), full ? FULL : PERSONAL_SLICE, r.getActorMembershipId(),
                    directory.ref(r.getActorMembershipId()), r.getReason(), r.getCreatedAt(),
                    version(r, rowsOf.getOrDefault(r.getRevision(), List.of()), full, me.getId(), directory, group),
                    eventsOf.getOrDefault(r.getRevision(), List.of()).stream()
                            .map(e -> obligationChange(e, group, directory)).toList()));
        });
    }

    private static ObligationChange obligationChange(GroupFinancialEvent event, ExpenseGroup group, Directory directory) {
        PositionParty business = event.getBusinessEntityId() == null ? null
                : businessParty(group, event.getBusinessEntityId());
        PositionParty debtor = event.getDebtorMembershipId() == null ? business : directory.party(event.getDebtorMembershipId());
        PositionParty creditor = event.getCreditorMembershipId() == null ? business
                : directory.party(event.getCreditorMembershipId());
        return new ObligationChange(event.getId(), event.getEventType(), event.getPositionId(), debtor, creditor,
                event.getAmount());
    }

    // ---------------------------------------------------------------- reads

    public record ExpenseFilter(LocalDate fromDate, LocalDate toDate, Long groupCategoryId, Long authorMembershipId,
                                Long participantMembershipId, String status, String searchTerm,
                                Long memberMembershipId) {}

    /**
     * Active members see every expense, including those before they joined. A former member sees only expenses they
     * authored (full view) or appeared in (personal slice).
     */
    public PageResponse<GroupExpenseSummary> list(Long userId, Long groupId, ExpenseFilter filter, Pageable pageable) {
        if (filter.fromDate() != null && filter.toDate() != null && filter.fromDate().isAfter(filter.toDate()))
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_DATE_RANGE,
                    "fromDate must not be after toDate");
        if (filter.status() != null && !Set.of(GroupExpense.POSTED, GroupExpense.REVERSED).contains(filter.status()))
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "status must be POSTED or REVERSED");
        String normalizedSearch = filter.searchTerm() == null ? null : filter.searchTerm().trim();
        if (normalizedSearch != null && normalizedSearch.isEmpty()) normalizedSearch = null;
        if (normalizedSearch != null && normalizedSearch.length() > 100)
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "searchTerm is too long");
        final String searchTerm = normalizedSearch;
        return access.read(() -> {
            Access caller = access.access(groupId, userId);
            GroupMembership me = caller.membership();
            if (filter.memberMembershipId() != null) {
                access.memberInGroup(groupId, filter.memberMembershipId());
                if (!me.isActive() && !filter.memberMembershipId().equals(me.getId()))
                    throw GroupAccess.permissionDenied("Former members can view only their own expenses");
            }
            Long viewer = me.isActive() ? null : me.getId();
            Page<GroupExpense> page = expenses.search(groupId, filter.fromDate(), filter.toDate(),
                    filter.groupCategoryId(), filter.authorMembershipId(), filter.status(),
                    filter.memberMembershipId(), filter.participantMembershipId(), viewer, searchTerm,
                    PageRequest.of(pageable.getPageNumber(), pageable.getPageSize()));
            List<Long> ids = page.getContent().stream().map(GroupExpense::getId).toList();
            Map<Long, List<GroupExpenseAllocation>> allocationsOf = ids.isEmpty() ? Map.of()
                    : allocations.findCurrent(ids).stream().collect(Collectors.groupingBy(GroupExpenseAllocation::getExpenseId));
            Map<Long, GroupExpenseRevision> revisionOf = ids.isEmpty() ? Map.of()
                    : revisions.findCurrent(ids).stream().collect(Collectors.toMap(GroupExpenseRevision::getExpenseId, r -> r));
            Directory directory = directory(page.getContent().stream().map(GroupExpense::getAuthorMembershipId).toList());
            return PageResponse.of(page, expense -> {
                List<GroupExpenseAllocation> rows = allocationsOf.getOrDefault(expense.getId(), List.of());
                boolean full = visibleInFull(me, expense);
                boolean business = GroupExpense.BUSINESS.equals(expense.getExpenseKind());
                BigDecimal myShare = rows.stream().filter(row -> row.getMembershipId().equals(me.getId()))
                        .map(GroupExpenseAllocation::getAmount).findFirst().orElse(null);
                return new GroupExpenseSummary(expense.getId(), groupId, expense.getRevision(), expense.getStatus(),
                        full ? FULL : PERSONAL_SLICE, expense.getAuthorMembershipId(),
                        directory.ref(expense.getAuthorMembershipId()), full ? expense.getAmount() : null,
                        expense.getTransactionDate(), expense.getDescription(), category(revisionOf.get(expense.getId())),
                        full ? expense.getSplitMethod() : null, full && !business ? rows.size() : null, myShare,
                        expense.getCreatedAt(), expense.getUpdatedAt(), expense.getExpenseKind(),
                        businessClaim(caller.group(), expense, directory));
            });
        });
    }

    public GroupExpenseResponse get(Long userId, Long groupId, Long expenseId) {
        return access.read(() -> {
            Access caller = access.access(groupId, userId);
            GroupMembership me = caller.membership();
            GroupExpense expense = expenses.findByIdAndGroupId(expenseId, groupId).orElseThrow(GroupExpenseService::expenseNotFound);
            boolean full = visibleInFull(me, expense);
            if (!full && !allocations.existsByExpenseIdAndMembershipId(expenseId, me.getId())) throw expenseNotFound();
            List<GroupExpenseAllocation> rows = allocations
                    .findByExpenseIdAndRevisionOrderByMembershipIdAsc(expenseId, expense.getRevision()).stream()
                    .filter(row -> full || row.getMembershipId().equals(me.getId())).toList();
            GroupExpenseRevision revision = revisions.findByExpenseIdAndRevision(expenseId, expense.getRevision())
                    .orElseThrow(() -> new IllegalStateException("Missing current expense revision"));
            List<Long> ids = new ArrayList<>(rows.stream().map(GroupExpenseAllocation::getMembershipId).toList());
            ids.add(expense.getAuthorMembershipId());
            Directory directory = directory(ids);
            List<AllocationResponse> items = rows.stream().map(row -> new AllocationResponse(row.getMembershipId(),
                    directory.person(row.getMembershipId()), row.getAmount(), full ? row.getPercentage() : null)).toList();
            return new GroupExpenseResponse(expense.getId(), groupId, expense.getRevision(), expense.getStatus(),
                    full ? FULL : PERSONAL_SLICE, expense.getAuthorMembershipId(),
                    directory.ref(expense.getAuthorMembershipId()), full ? expense.getAmount() : null,
                    expense.getTransactionDate(), expense.getDescription(), category(revision),
                    full ? expense.getSplitMethod() : null, items, expense.getCreatedAt(), expense.getUpdatedAt(),
                    expense.getExpenseKind(), businessClaim(caller.group(), expense, directory));
        });
    }

    /** Only business expenses carry a claim; it is visible to whoever may see the expense in full (members/claimant). */
    private BusinessClaim businessClaim(ExpenseGroup group, GroupExpense expense, Directory directory) {
        if (!GroupExpense.BUSINESS.equals(expense.getExpenseKind())) return null;
        return new BusinessClaim(businessParty(group, expense.getBusinessEntityId()), expense.getClaimantMembershipId(),
                directory.ref(expense.getClaimantMembershipId()), expense.getAmount());
    }

    /**
     * Positions computed from their events. Shared pairs come first by (lower, higher) membership ID; business claims
     * by employee membership ID. Former members see only positions they are party to.
     */
    public PageResponse<PositionResponse> positions(Long userId, Long groupId, Long membershipId, boolean outstandingOnly,
                                                    Pageable pageable) {
        return access.read(() -> {
            Access caller = access.access(groupId, userId);
            GroupMembership me = caller.membership();
            Long filter = membershipId;
            if (filter != null) access.memberInGroup(groupId, filter);
            if (!me.isActive()) {
                if (filter != null && !filter.equals(me.getId()))
                    throw GroupAccess.permissionDenied("Former members can view only their own positions");
                filter = me.getId();
            }
            Page<GroupBalanceReader.Position> page = balanceReader.positions(groupId, filter, outstandingOnly, pageable);
            return PageResponse.of(page, positionResponses(caller.group(), page.getContent()));
        });
    }

    public PositionResponse position(Long userId, Long groupId, Long positionId) {
        return access.read(() -> {
            Access caller = access.access(groupId, userId);
            Long filter = caller.membership().isActive() ? null : caller.membership().getId();
            var page = balanceReader.positions(groupId, filter, false, PageRequest.of(0, 1), positionId);
            if (page.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND, ErrorCode.GROUP_POSITION_NOT_FOUND,
                    "This balance was not found");
            return positionResponses(caller.group(), page.getContent()).getFirst();
        });
    }

    private List<PositionResponse> positionResponses(ExpenseGroup group, List<GroupBalanceReader.Position> positions) {
        Directory directory = directory(positions.stream()
                .flatMap(p -> Stream.of(p.lower(), p.higher(), p.employee()))
                .filter(java.util.Objects::nonNull).toList());
        return positions.stream().map(p -> {
            boolean claim = GroupPosition.BUSINESS_CLAIM.equals(p.kind());
            PositionParty first = claim ? businessParty(group, p.business()) : directory.party(p.lower());
            PositionParty second = directory.party(claim ? p.employee() : p.higher());
            BigDecimal balance = p.signed().setScale(2);
            PositionParty debtor = balance.signum() > 0 ? first : balance.signum() < 0 ? second : null;
            PositionParty creditor = balance.signum() > 0 ? second : balance.signum() < 0 ? first : null;
            return new PositionResponse(p.id(), p.kind(), p.revision(), List.of(first, second), debtor,
                    creditor, balance.abs());
        }).toList();
    }

    /**
     * Per-member lifetime paid/share and current net outstanding. Active members get every membership (ascending ID)
     * and group totals, plus the business entity's offsetting side in a business group; a former member gets only
     * their own row.
     */
    public BalancesResponse balances(Long userId, Long groupId, Pageable pageable) {
        return access.read(() -> {
            Access caller = access.access(groupId, userId);
            GroupMembership me = caller.membership();
            ExpenseGroup group = caller.group();
            boolean business = isBusiness(group);
            String currency = group.getCurrency();
            if (!me.isActive()) {
                List<MemberBalance> items = List.of();
                if (pageable.getPageNumber() == 0) {
                    List<Long> ids = List.of(me.getId());
                    items = List.of(balance(me, views.people(List.of(me.getUserId())), balanceReader.paid(groupId, ids),
                            business ? null : balanceReader.share(groupId, ids), balanceReader.net(groupId, ids)));
                }
                return new BalancesResponse(groupId, currency, PERSONAL_SLICE, null, null,
                        new PageResponse<>(items, pageable.getPageNumber(), pageable.getPageSize(), 1, 1),
                        group.getGroupType(), null);
            }
            Page<GroupMembership> page = memberships.findByGroupId(groupId,
                    PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by(Sort.Direction.ASC, "id")));
            List<Long> ids = page.getContent().stream().map(GroupMembership::getId).toList();
            Map<Long, BigDecimal> paid = balanceReader.paid(groupId, ids);
            Map<Long, BigDecimal> share = business ? null : balanceReader.share(groupId, ids);
            Map<Long, BigDecimal> net = balanceReader.net(groupId, ids);
            GroupViews.People people = views.people(page.getContent().stream().map(GroupMembership::getUserId).toList());
            Object[] totals = expenses.postedTotals(groupId).get(0);
            GroupBalanceReader.BusinessTotals claims = business ? balanceReader.businessTotals(groupId) : null;
            BusinessBalance businessBalance = business ? new BusinessBalance(
                    businessParty(group, businessEntity(groupId).getId()),
                    claims.receivable().subtract(claims.liability()).setScale(2),
                    claims.liability().setScale(2), claims.receivable().setScale(2), true) : null;
            return new BalancesResponse(groupId, currency, FULL, decimal(totals[1]), ((Number) totals[0]).longValue(),
                    PageResponse.of(page, m -> balance(m, people, paid, share, net)),
                    group.getGroupType(), businessBalance);
        });
    }

    /**
     * Current nonzero business claim balances by employee membership ID (positive means the business owes the
     * employee). Callers that need a stable answer must hold the group lock.
     */
    Map<Long, BigDecimal> businessClaimBalances(Long groupId) {
        Ledger ledger = ledger(groupId);
        Map<Long, BigDecimal> result = new HashMap<>();
        ledger.positions().values().stream().filter(p -> GroupPosition.BUSINESS_CLAIM.equals(p.getKind()))
                .forEach(p -> {
                    BigDecimal balance = ledger.signed().getOrDefault(p.getId(), BigDecimal.ZERO);
                    if (balance.signum() != 0) result.put(p.getEmployeeMembershipId(), balance);
                });
        return result;
    }

    // ---------------------------------------------------------------- parsing

    /** {@code split} is null for a business draft; {@code claimantMembershipId} is only ever set without a split. */
    record Draft(Long expectedGroupRevision, BigDecimal amount, LocalDate transactionDate, String description,
                 Long categoryId, GroupSplit.Result split, Long claimantMembershipId, JsonNode privatePosting) {}

    private Draft parse(JsonNode json) {
        StrictBody body = StrictBody.of(json, "expectedGroupRevision", "amount", "transactionDate", "description",
                "groupCategoryId", "split", "myPersonalPosting", "payerMembershipId", "claimantMembershipId");
        Long expected = body.revision("expectedGroupRevision");
        Fields fields = fields(body);
        if (body.has("payerMembershipId"))
            body.reject("payerMembershipId", "The payer is always the signed-in author and cannot be chosen");
        Long claimant = body.has("claimantMembershipId") ? body.id("claimantMembershipId") : null;
        if (body.has("claimantMembershipId") && body.has("split"))
            body.reject("claimantMembershipId", "A claimant applies only to business expenses, which have no split");
        body.throwIfInvalid();
        return draft(expected, fields, claimant, "", json == null ? null : json.get("myPersonalPosting"));
    }

    /** Financial fields as read; {@code split} is false when no split object was sent. */
    private record Fields(BigDecimal amount, LocalDate transactionDate, String description, Long categoryId,
                          boolean split, String method, List<Long> ids, List<BigDecimal> values) {}

    private static Fields fields(StrictBody body) {
        BigDecimal rawAmount = body.decimal("amount", true);
        LocalDate date = date(body);
        String description = description(body);
        Long categoryId = body.has("groupCategoryId") ? body.id("groupCategoryId") : null;
        String method = null;
        List<Long> ids = new ArrayList<>();
        List<BigDecimal> values = new ArrayList<>();
        StrictBody split = body.has("split") ? body.object("split", "method", "participants") : null;
        if (split != null) {
            method = split.text("method", true);
            if (method != null && !GroupSplit.METHODS.contains(method))
                split.reject("method", "Method must be EQUAL, EXACT or PERCENT");
            String valueField = GroupSplit.EXACT.equals(method) ? "amount"
                    : GroupSplit.PERCENT.equals(method) ? "percentage" : null;
            List<StrictBody> items = valueField == null
                    ? split.array("participants", GroupSplit.MAX_PARTICIPANTS, "membershipId")
                    : split.array("participants", GroupSplit.MAX_PARTICIPANTS, "membershipId", valueField);
            if (items != null) {
                for (StrictBody item : items) {
                    ids.add(item.id("membershipId"));
                    values.add(valueField == null ? null : item.decimal(valueField, true));
                }
            }
        }
        return new Fields(rawAmount, date, description, categoryId, split != null, method, ids, values);
    }

    /** Range/scale checks and allocation of already type-checked fields; error keys carry {@code prefix}. */
    private static Draft draft(Long expectedGroupRevision, Fields fields, Long claimant, String prefix) {
        return draft(expectedGroupRevision, fields, claimant, prefix, null);
    }

    private static Draft draft(Long expectedGroupRevision, Fields fields, Long claimant, String prefix,
                               JsonNode privatePosting) {
        return prefixed(prefix, () -> {
            BigDecimal amount = GroupSplit.amount("amount", fields.amount(), false);
            List<Share> shares = new ArrayList<>();
            for (int i = 0; i < fields.ids().size(); i++) {
                String field = "split.participants[" + i + "].";
                BigDecimal value = fields.values().get(i);
                shares.add(switch (fields.method()) {
                    case GroupSplit.EXACT -> new Share(fields.ids().get(i), GroupSplit.amount(field + "amount", value, true), null);
                    case GroupSplit.PERCENT -> new Share(fields.ids().get(i), null, GroupSplit.percentage(field + "percentage", value));
                    default -> new Share(fields.ids().get(i), null, null);
                });
            }
            return new Draft(expectedGroupRevision, amount, fields.transactionDate(), fields.description(),
                    fields.categoryId(), fields.split() ? GroupSplit.allocate(fields.method(), amount, shares) : null,
                    claimant, privatePosting);
        });
    }

    /** Re-keys field errors of {@code work} under {@code prefix} (for example {@code replacement.amount}). */
    private static <T> T prefixed(String prefix, Supplier<T> work) {
        if (prefix.isEmpty()) return work.get();
        try {
            return work.get();
        } catch (ApiException error) {
            if (error.getErrors() == null) throw error;
            Map<String, String> errors = new LinkedHashMap<>();
            error.getErrors().forEach((field, message) -> errors.put(prefix + field, message));
            throw new ApiException(error.getStatus(), error.getCode(), error.getMessage(), errors);
        }
    }

    /** A correction ({@code replacement} set) or reversal request; {@code reason} is trimmed. */
    record Change(Long expectedGroupRevision, Long expectedRevision, String reason, Draft replacement,
                  JsonNode privatePosting) {}

    private static Change parseChange(JsonNode json, boolean correction, boolean reasonRequired) {
        StrictBody body = correction
                ? StrictBody.of(json, "expectedGroupRevision", "expectedRevision", "reason", "replacement",
                        "myPersonalPosting")
                : StrictBody.of(json, "expectedGroupRevision", "expectedRevision", "reason", "myPersonalPosting");
        Long expectedGroup = body.revision("expectedGroupRevision");
        Long expected = body.revision("expectedRevision");
        String reason = reason(body, reasonRequired);
        Fields fields = null;
        if (correction) {
            StrictBody replacement = body.object("replacement", "amount", "transactionDate", "description",
                    "groupCategoryId", "split", "payerMembershipId", "claimantMembershipId");
            if (replacement != null) {
                fields = fields(replacement);
                if (replacement.has("payerMembershipId"))
                    replacement.reject("payerMembershipId", "The payer is always the author and cannot change");
                if (replacement.has("claimantMembershipId"))
                    replacement.reject("claimantMembershipId", "The claimant is always the author and cannot change");
            }
        }
        body.throwIfInvalid();
        return new Change(expectedGroup, expected, reason,
                fields == null ? null : draft(expectedGroup, fields, null, REPLACEMENT),
                json == null ? null : json.get("myPersonalPosting"));
    }

    private static String reason(StrictBody body, boolean required) {
        String raw = body.text("reason", required);
        if (raw == null) return null;
        String trimmed = raw.strip();
        if (trimmed.isEmpty()) {
            if (required) body.reject("reason", "Reason is required");
            return null;
        }
        if (trimmed.length() > 500) body.reject("reason", "Reason must be at most 500 characters");
        return trimmed;
    }

    private static LocalDate date(StrictBody body) {
        String text = body.text("transactionDate", true);
        if (text == null) return null;
        try {
            LocalDate date = LocalDate.parse(text);
            if (date.getYear() >= 1000 && date.getYear() <= 9999) return date;
        } catch (DateTimeParseException ignored) {
            // reported below
        }
        body.reject("transactionDate", "Transaction date must be a valid YYYY-MM-DD date");
        return null;
    }

    private static String description(StrictBody body) {
        String raw = body.text("description", true);
        if (raw == null) return null;
        String trimmed = raw.strip();
        if (trimmed.isEmpty()) body.reject("description", "Description must not be blank");
        else if (trimmed.length() > 500) body.reject("description", "Description must be at most 500 characters");
        return trimmed;
    }

    record SharePayload(Long membershipId, String amount, String percentage) {}

    record CreatePayload(String schema, Long groupId, Long expectedGroupRevision, String amount, String transactionDate,
                         String description, Long groupCategoryId, String method, List<SharePayload> participants) {}

    /** Versioned canonical payload: normalized amounts/percentages and participants sorted by membership ID. */
    private static CreatePayload payload(Long groupId, Draft draft) {
        GroupSplit.Result split = draft.split();
        List<SharePayload> participants = split.allocations().stream()
                .map(a -> new SharePayload(a.membershipId(),
                        GroupSplit.EXACT.equals(split.method()) ? a.amount().toPlainString() : null,
                        a.percentage() == null ? null : a.percentage().toPlainString()))
                .toList();
        return new CreatePayload(CREATE_SCHEMA, groupId, draft.expectedGroupRevision(), draft.amount().toPlainString(),
                draft.transactionDate().toString(), draft.description(), draft.categoryId(), split.method(), participants);
    }

    record BusinessCreatePayload(String schema, Long groupId, Long expectedGroupRevision, String amount,
                                 String transactionDate, String description, Long groupCategoryId,
                                 Long claimantMembershipId) {}

    /** Versioned canonical payload of a draft without a split (a business claim); the claimant is kept as sent. */
    private static BusinessCreatePayload businessPayload(Long groupId, Draft draft) {
        return new BusinessCreatePayload(BUSINESS_CREATE_SCHEMA, groupId, draft.expectedGroupRevision(),
                draft.amount().toPlainString(), draft.transactionDate().toString(), draft.description(),
                draft.categoryId(), draft.claimantMembershipId());
    }

    record CorrectPayload(String schema, Long groupId, Long expenseId, Long expectedGroupRevision,
                          Long expectedRevision, String reason, CreatePayload replacement) {}

    record BusinessCorrectPayload(String schema, Long groupId, Long expenseId, Long expectedGroupRevision,
                                  Long expectedRevision, String reason, BusinessCreatePayload replacement) {}

    record ReversePayload(String schema, Long groupId, Long expenseId, Long expectedGroupRevision,
                          Long expectedRevision, String reason) {}

    record ProjectedCreatePayload(String schema, Object operation, JsonNode myPersonalPosting) {}

    /** The replacement is canonicalized exactly like a creation payload and nested under its own schema. */
    private static Object correctionPayload(Long groupId, Long expenseId, Change change) {
        Draft replacement = change.replacement();
        return replacement.split() == null
                ? new BusinessCorrectPayload(BUSINESS_CORRECT_SCHEMA, groupId, expenseId, change.expectedGroupRevision(),
                        change.expectedRevision(), change.reason(), businessPayload(groupId, replacement))
                : new CorrectPayload(CORRECT_SCHEMA, groupId, expenseId, change.expectedGroupRevision(),
                        change.expectedRevision(), change.reason(), payload(groupId, replacement));
    }

    // ---------------------------------------------------------------- rule checks

    /**
     * Kind gate and shape check against the (immutable) group type, then the archive and revision preconditions. A
     * shared expense needs a split and no claimant; a business expense has no split.
     */
    private void requirePostable(ExpenseGroup group, Draft draft) {
        requireShape(group, draft, "");
        requireActiveGroup(group);
        requireRevision(group.getRevision(), draft.expectedGroupRevision(), "group");
    }

    private void requireShape(ExpenseGroup group, Draft draft, String prefix) {
        requireEnabledFor(group);
        if (isBusiness(group) && draft.split() != null)
            throw validation(prefix + "split",
                    "Business expenses have no split: the business owes the claimant the full amount");
        if (!isBusiness(group)) {
            if (draft.claimantMembershipId() != null)
                throw validation(prefix + "claimantMembershipId", "A claimant applies only to business expenses");
            if (draft.split() == null) throw validation(prefix + "split", "Split is required");
        }
    }

    /** The claimant is always the signed-in author; naming anyone else is refused. */
    private static void requireClaimant(Draft draft, GroupMembership me) {
        if (draft.claimantMembershipId() != null && !draft.claimantMembershipId().equals(me.getId()))
            throw GroupAccess.permissionDenied("You can claim only an expense you paid yourself");
    }

    private static ApiException validation(String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, "Request validation failed",
                Map.of(field, message));
    }

    private List<GroupMembership> readParticipants(Long groupId, Draft draft) {
        if (draft.split() == null) return List.of();
        List<Long> ids = draft.split().allocations().stream().map(Allocation::membershipId).toList();
        return memberships.findAllById(ids).stream().filter(m -> groupId.equals(m.getGroupId())).toList();
    }

    private static void checkParticipants(Draft draft, Map<Long, GroupMembership> members) {
        if (draft.split() == null) return;
        for (Allocation allocation : draft.split().allocations()) {
            GroupMembership member = members.get(allocation.membershipId());
            if (member == null)
                throw new ApiException(HttpStatus.NOT_FOUND, ErrorCode.GROUP_MEMBER_NOT_FOUND, "Group member not found",
                        Map.of("split.participants", "Every participant must be a member of this group"));
            if (!member.isActive())
                throw new ApiException(HttpStatus.CONFLICT, ErrorCode.MEMBER_INACTIVE,
                        "Only active members can take part in a new expense",
                        Map.of("split.participants", "Participant " + member.getId() + " is no longer an active member"));
        }
    }

    private static GroupCategory checkCategory(GroupCategory category) {
        if (category == null)
            throw new ApiException(HttpStatus.NOT_FOUND, ErrorCode.GROUP_CATEGORY_NOT_FOUND, "Group category not found");
        if (!GroupCategory.ACTIVE.equals(category.getStatus()))
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.CATEGORY_INACTIVE, "This group category is inactive");
        return category;
    }

    private static boolean visibleInFull(GroupMembership viewer, GroupExpense expense) {
        return viewer.isActive() || viewer.getId().equals(expense.getAuthorMembershipId());
    }

    static ApiException expenseNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.GROUP_EXPENSE_NOT_FOUND, "Group expense not found");
    }

    // ---------------------------------------------------------------- helpers

    /** Membership ID to public identity, batch-resolved. */
    private final class Directory {
        private final Map<Long, Long> userOf = new HashMap<>();
        private final GroupViews.People people;

        Directory(Collection<Long> membershipIds) {
            List<Long> ids = membershipIds.stream().distinct().toList();
            if (!ids.isEmpty()) memberships.findAllById(ids).forEach(m -> userOf.put(m.getId(), m.getUserId()));
            people = views.people(userOf.values());
        }

        PersonRef person(Long membershipId) {
            return people.of(userOf.get(membershipId));
        }

        MemberRef ref(Long membershipId) {
            return memberRef(membershipId, person(membershipId));
        }

        PositionParty party(Long membershipId) {
            PersonRef person = person(membershipId);
            return new PositionParty("MEMBER", membershipId, person == null ? null : person.username(),
                    person == null ? null : person.displayName(), null, null, null);
        }
    }

    /** The business side of a claim: identified by group and entity, named after the group, never a member. */
    private static PositionParty businessParty(ExpenseGroup group, Long businessEntityId) {
        return new PositionParty("BUSINESS", null, null, null, group.getId(), businessEntityId, group.getName());
    }

    /** Every business group has exactly one entity (backfilled by V14 and created with the group). */
    private GroupBusinessEntity businessEntity(Long groupId) {
        return businessEntities.findByGroupId(groupId)
                .orElseThrow(() -> new IllegalStateException("Business group has no business entity"));
    }

    private Directory directory(Collection<Long> membershipIds) {
        return new Directory(membershipIds);
    }

    private static MemberRef memberRef(Long membershipId, PersonRef person) {
        return new MemberRef(membershipId, person == null ? null : person.username(),
                person == null ? null : person.displayName());
    }

    private static CategoryRef category(GroupExpenseRevision revision) {
        return revision == null || revision.getGroupCategoryId() == null ? null
                : new CategoryRef(revision.getGroupCategoryId(), revision.getCategoryName());
    }

    /**
     * Event sums of one group. {@code signed} is per position: positive means the first party owes the second (lower
     * owes higher for a shared pair; the business owes the employee for a claim). {@code memberNet} is credits owed to
     * a member minus their debts; {@code businessNet} uses the same convention for the business entity, so it plus all
     * member nets is zero.
     */
    private record Ledger(Map<Long, GroupPosition> positions, Map<Long, BigDecimal> signed,
                          Map<Long, BigDecimal> memberNet, BigDecimal businessNet, BigDecimal liability,
                          BigDecimal receivable) {}

    private Ledger ledger(Long groupId) {
        Map<Long, GroupPosition> byId = positions.findForGroup(groupId, null).stream()
                .collect(Collectors.toMap(GroupPosition::getId, p -> p));
        Map<Long, BigDecimal> signed = new HashMap<>();
        Map<Long, BigDecimal> net = new HashMap<>();
        for (Object[] row : events.sumsByPositionAndDebtor(groupId)) {
            GroupPosition position = byId.get((Long) row[0]);
            Long debtor = (Long) row[1];
            BigDecimal amount = decimal(row[2]);
            boolean claim = GroupPosition.BUSINESS_CLAIM.equals(position.getKind());
            Long first = claim ? null : position.getLowerMembershipId();
            Long second = claim ? position.getEmployeeMembershipId() : position.getHigherMembershipId();
            boolean firstOwes = java.util.Objects.equals(first, debtor);
            signed.merge(position.getId(), firstOwes ? amount : amount.negate(), BigDecimal::add);
            Long creditor = firstOwes ? second : first;
            if (debtor != null) net.merge(debtor, amount.negate(), BigDecimal::add);
            if (creditor != null) net.merge(creditor, amount, BigDecimal::add);
        }
        BigDecimal liability = BigDecimal.ZERO;
        BigDecimal receivable = BigDecimal.ZERO;
        for (Map.Entry<Long, BigDecimal> entry : signed.entrySet()) {
            if (!GroupPosition.BUSINESS_CLAIM.equals(byId.get(entry.getKey()).getKind())) continue;
            if (entry.getValue().signum() > 0) liability = liability.add(entry.getValue());
            else receivable = receivable.add(entry.getValue().negate());
        }
        return new Ledger(byId, signed, net, receivable.subtract(liability), liability, receivable);
    }

    /** {@code share} is null for business groups, whose members have claims rather than shares. */
    private static MemberBalance balance(GroupMembership member, GroupViews.People people, Map<Long, BigDecimal> paid,
                                         Map<Long, BigDecimal> share, Map<Long, BigDecimal> net) {
        return new MemberBalance(member.getId(), people.of(member.getUserId()), member.getStatus(),
                paid.getOrDefault(member.getId(), ZERO), share == null ? null : share.getOrDefault(member.getId(), ZERO),
                net.getOrDefault(member.getId(), ZERO).setScale(2));
    }

    private static BigDecimal decimal(Object value) {
        BigDecimal number = value instanceof BigDecimal d ? d : new BigDecimal(value.toString());
        return number.setScale(2);
    }

}
