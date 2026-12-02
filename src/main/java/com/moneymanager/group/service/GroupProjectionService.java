package com.moneymanager.group.service;

import static com.moneymanager.group.service.GroupAccess.requireActiveMember;

import com.moneymanager.account.entity.Account;
import com.moneymanager.account.entity.AccountGroup;
import com.moneymanager.account.entity.AccountStatus;
import com.moneymanager.account.repository.AccountRepository;
import com.moneymanager.account.service.LedgerBalanceService;
import com.moneymanager.category.entity.Category;
import com.moneymanager.category.entity.CategoryStatus;
import com.moneymanager.category.entity.CategoryType;
import com.moneymanager.category.repository.CategoryRepository;
import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.group.dto.GroupExpenseDtos.GroupWriteAck;
import com.moneymanager.group.dto.GroupProjectionDtos;
import com.moneymanager.group.dto.GroupProjectionDtos.PartyMapping;
import com.moneymanager.group.dto.GroupProjectionDtos.PendingItem;
import com.moneymanager.group.dto.GroupProjectionDtos.PrivateEffect;
import com.moneymanager.group.dto.GroupProjectionDtos.ProjectionAck;
import com.moneymanager.group.dto.GroupProjectionDtos.ProjectionItem;
import com.moneymanager.group.dto.GroupProjectionDtos.ProjectionPage;
import com.moneymanager.group.dto.GroupProjectionDtos.ProjectionPreview;
import com.moneymanager.group.dto.GroupProjectionDtos.ProjectionRequest;
import com.moneymanager.group.entity.ExpenseGroup;
import com.moneymanager.group.entity.GroupExpense;
import com.moneymanager.group.entity.GroupExpenseAllocation;
import com.moneymanager.group.entity.GroupExpenseRevision;
import com.moneymanager.group.entity.GroupMembership;
import com.moneymanager.group.entity.GroupSettlementCompensation;
import com.moneymanager.group.entity.GroupSettlementReceipt;
import com.moneymanager.group.entity.GroupSettlementReceiptAllocation;
import com.moneymanager.group.repository.ExpenseGroupRepository;
import com.moneymanager.group.repository.GroupExpenseAllocationRepository;
import com.moneymanager.group.repository.GroupExpenseRepository;
import com.moneymanager.group.repository.GroupExpenseRevisionRepository;
import com.moneymanager.group.repository.GroupFinancialEventRepository;
import com.moneymanager.group.repository.GroupMembershipRepository;
import com.moneymanager.group.repository.GroupSettlementCompensationRepository;
import com.moneymanager.group.repository.GroupSettlementReceiptAllocationRepository;
import com.moneymanager.group.repository.GroupSettlementReceiptRepository;
import com.moneymanager.transaction.entity.AccountEntry;
import com.moneymanager.transaction.entity.EntryKind;
import com.moneymanager.transaction.entity.FinancialTransaction;
import com.moneymanager.transaction.entity.TransactionStatus;
import com.moneymanager.transaction.entity.TransactionType;
import com.moneymanager.transaction.repository.AccountEntryRepository;
import com.moneymanager.transaction.repository.FinancialTransactionRepository;
import com.moneymanager.transaction.repository.TransactionCategoryHistoryRepository;
import com.moneymanager.transaction.repository.TransactionDependencyRepository;
import com.moneymanager.transaction.service.FinancialIdempotencyStore;
import com.moneymanager.transaction.service.FinancialIdempotencyStore.StoredResponse;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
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
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Owner-private projections of immutable group sources. The group ledger remains authoritative; this service only
 * writes the authenticated owner's selected private accounts and reportable expense component.
 */
@Service
public class GroupProjectionService {
    private static final BigDecimal ZERO = new BigDecimal("0.00");
    private static final String ACCEPT_EXPENSE = "PERSONAL_GROUP_EXPENSE_ACCEPT";
    private static final String ACCEPT_SETTLEMENT = "PERSONAL_GROUP_SETTLEMENT_ACCEPT";
    private static final String ACCEPT_COMPENSATION = "PERSONAL_GROUP_COMPENSATION_ACCEPT";
    private static final RowMapper<Head> HEAD_MAPPER = (rs, row) -> new Head(rs.getLong("id"),
            rs.getLong("projection_revision"), rs.getLong("accepted_source_revision"), rs.getString("state"));

    private final boolean enabled;
    private final GroupAccess access;
    private final UserRepository users;
    private final ExpenseGroupRepository groups;
    private final GroupMembershipRepository memberships;
    private final GroupExpenseRepository expenses;
    private final GroupExpenseRevisionRepository revisions;
    private final GroupExpenseAllocationRepository allocations;
    private final GroupSettlementReceiptRepository receipts;
    private final GroupSettlementReceiptAllocationRepository receiptAllocations;
    private final GroupSettlementCompensationRepository compensations;
    private final GroupFinancialEventRepository events;
    private final AccountRepository accounts;
    private final CategoryRepository categories;
    private final FinancialTransactionRepository transactions;
    private final AccountEntryRepository entries;
    private final TransactionDependencyRepository dependencies;
    private final TransactionCategoryHistoryRepository categoryHistory;
    private final LedgerBalanceService balances;
    private final FinancialIdempotencyStore idempotency;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public GroupProjectionService(@Value("${app.features.group-personal-projection:false}") boolean enabled,
            GroupAccess access, UserRepository users, ExpenseGroupRepository groups, GroupMembershipRepository memberships,
            GroupExpenseRepository expenses, GroupExpenseRevisionRepository revisions,
            GroupExpenseAllocationRepository allocations, GroupSettlementReceiptRepository receipts,
            GroupSettlementReceiptAllocationRepository receiptAllocations,
            GroupSettlementCompensationRepository compensations, GroupFinancialEventRepository events,
            AccountRepository accounts, CategoryRepository categories,
            FinancialTransactionRepository transactions, AccountEntryRepository entries,
            TransactionDependencyRepository dependencies, TransactionCategoryHistoryRepository categoryHistory,
            LedgerBalanceService balances, FinancialIdempotencyStore idempotency, JdbcTemplate jdbc,
            ObjectMapper mapper) {
        this.enabled = enabled;
        this.access = access;
        this.users = users;
        this.groups = groups;
        this.memberships = memberships;
        this.expenses = expenses;
        this.revisions = revisions;
        this.allocations = allocations;
        this.receipts = receipts;
        this.receiptAllocations = receiptAllocations;
        this.compensations = compensations;
        this.events = events;
        this.accounts = accounts;
        this.categories = categories;
        this.transactions = transactions;
        this.entries = entries;
        this.dependencies = dependencies;
        this.categoryHistory = categoryHistory;
        this.balances = balances;
        this.idempotency = idempotency;
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public boolean enabled() {
        return enabled;
    }

    private record SourceKey(String kind, Long id) {}
    private record BacklogRow(SourceKey source, Long groupId, Long accepted, Long latest,
                              Long projectionRevision, String state, SourceKey postingSource,
                              String groupName, String sourceLabel) {}

    @Transactional(readOnly = true)
    public ProjectionPage list(Long userId, Long groupId, String state, int page, int size, boolean includeSourceLabels) {
        return list(userId, groupId, state, page, size, includeSourceLabels, null);
    }

    @Transactional(readOnly = true)
    public ProjectionItem expenseItem(Long userId, Long expenseId) {
        if (expenseId == null || expenseId < 1) throw bad("expenseId", "Invalid expense");
        ProjectionPage page = list(userId, null, null, 0, 1, false, expenseId);
        return page.items().isEmpty() ? null : page.items().getFirst();
    }

    private ProjectionPage list(Long userId, Long groupId, String state, int page, int size,
                                boolean includeSourceLabels, Long expenseId) {
        requireUser(userId);
        if (page < 0 || size < 1 || size > 100)
            throw bad("page", "Page must be non-negative and size must be from 1 to 100");
        if (state != null && !Set.of("NOT_TRACKING", "CURRENT", "REVIEW_REQUIRED", "AWAITING_ACCOUNT").contains(state))
            throw bad("state", "Invalid reconciliation state");
        if (groupId != null) access.access(groupId, userId);
        String sourceFilter = "i.user_id = ?" + (groupId == null ? "" : " AND i.group_id = ?")
                + (expenseId == null ? "" : " AND i.source_kind = 'EXPENSE' AND i.source_id = ?");
        String resolved = """
                WITH ranked AS (
                  SELECT i.*, ROW_NUMBER() OVER (
                    PARTITION BY i.user_id, i.source_kind, i.source_id
                    ORDER BY i.source_revision DESC, i.id DESC) AS source_rank
                  FROM personal_group_reconciliation_items i WHERE
                """ + sourceFilter + """
                ), resolved AS (
                  SELECT i.id, i.source_kind, i.source_id, i.group_id,
                    COALESCE(e.revision, i.source_revision) AS latest_revision,
                    h.accepted_source_revision, h.projection_revision,
                    c.original_receipt_id, g.name AS group_name, g.group_type,
                    e.description AS expense_description, e.expense_kind,
                    r.transaction_date AS receipt_date, r.settlement_id,
                    CASE
                      WHEN h.id IS NULL THEN 'NOT_TRACKING'
                      WHEN i.source_kind='COMPENSATION' THEN
                        CASE WHEN i.status='ACCEPTED' THEN 'CURRENT' ELSE 'REVIEW_REQUIRED' END
                      WHEN i.status='AWAITING_ACCOUNT' OR h.state='AWAITING_ACCOUNT' THEN 'AWAITING_ACCOUNT'
                      WHEN h.accepted_source_revision < COALESCE(e.revision, i.source_revision)
                        OR i.status='REVIEW_REQUIRED' THEN 'REVIEW_REQUIRED'
                      ELSE 'CURRENT'
                    END AS display_state
                  FROM ranked i
                  JOIN expense_groups g ON g.id=i.group_id
                  LEFT JOIN group_expenses e ON i.source_kind='EXPENSE' AND e.id=i.source_id
                    AND e.group_id=i.group_id
                  LEFT JOIN group_settlement_compensations c ON i.source_kind='COMPENSATION'
                    AND c.id=i.source_id AND c.group_id=i.group_id
                  LEFT JOIN group_settlement_receipts r ON r.group_id=i.group_id
                    AND r.id=CASE WHEN i.source_kind='SETTLEMENT' THEN i.source_id
                                  WHEN i.source_kind='COMPENSATION' THEN c.original_receipt_id ELSE NULL END
                  LEFT JOIN personal_group_projection_heads h ON h.user_id=i.user_id
                    AND h.source_kind=CASE WHEN i.source_kind='COMPENSATION' THEN 'SETTLEMENT' ELSE i.source_kind END
                    AND h.source_id=CASE WHEN i.source_kind='COMPENSATION' THEN c.original_receipt_id ELSE i.source_id END
                  WHERE i.source_rank=1
                )
                """;
        String filter = state == null ? "" : " WHERE display_state = ?";
        List<Object> args = new ArrayList<>();
        args.add(userId);
        if (groupId != null) args.add(groupId);
        if (expenseId != null) args.add(expenseId);
        if (state != null) args.add(state);
        Long total = jdbc.queryForObject(resolved + "SELECT COUNT(*) FROM resolved" + filter, Long.class, args.toArray());
        args.add(size);
        args.add((long) page * size);
        List<BacklogRow> rows = jdbc.query(resolved + "SELECT * FROM resolved" + filter
                + " ORDER BY id DESC, source_kind, source_id LIMIT ? OFFSET ?", (rs, row) -> {
            SourceKey source = new SourceKey(rs.getString("source_kind"), rs.getLong("source_id"));
            SourceKey posting = "COMPENSATION".equals(source.kind())
                    ? new SourceKey("SETTLEMENT", nullableLong(rs, "original_receipt_id")) : source;
            String label = null;
            if (includeSourceLabels && "EXPENSE".equals(source.kind()) && rs.getString("expense_description") != null)
                label = ("BUSINESS".equals(rs.getString("expense_kind")) ? "Work expense: " : "Shared expense: ")
                        + rs.getString("expense_description");
            else if (includeSourceLabels && "SETTLEMENT".equals(source.kind()) && rs.getDate("receipt_date") != null)
                label = ("BUSINESS_EXPENSES".equals(rs.getString("group_type"))
                        ? "Confirmed reimbursement" : "Confirmed payment") + " - " + rs.getDate("receipt_date");
            else if (includeSourceLabels && "COMPENSATION".equals(source.kind())
                    && nullableLong(rs, "settlement_id") != null)
                label = "Correction to confirmed payment #" + rs.getLong("settlement_id");
            return new BacklogRow(source, rs.getLong("group_id"), nullableLong(rs, "accepted_source_revision"),
                    nullableLong(rs, "latest_revision"), nullableLong(rs, "projection_revision"),
                    rs.getString("display_state"), posting, includeSourceLabels ? rs.getString("group_name") : null, label);
        }, args.toArray());
        Map<SourceKey, List<Long>> postingIds = transactionIds(userId, rows.stream().map(BacklogRow::postingSource).toList());
        Map<SourceKey, List<PendingItem>> history = pendingItems(userId, rows.stream().map(BacklogRow::source).toList());
        List<ProjectionItem> items = rows.stream().map(row -> new ProjectionItem(
                row.source().kind(), row.source().id(), row.groupId(), row.accepted(), row.latest(),
                row.projectionRevision(), row.state(), postingIds.getOrDefault(row.postingSource(), List.of()),
                history.getOrDefault(row.source(), List.of()), row.groupName(), row.sourceLabel())).toList();
        return new ProjectionPage(items, page, size, total == null ? 0 : total,
                total == null || total == 0 ? 0 : (int) Math.ceil((double) total / size));
    }

    @Transactional(readOnly = true)
    public GroupProjectionDtos.SettlementSource settlementSource(Long userId, Long receiptId) {
        requireUser(userId);
        List<GroupProjectionDtos.SettlementSource> result = jdbc.query("""
                SELECT r.group_id, r.settlement_id FROM group_settlement_receipts r
                JOIN group_memberships m ON m.group_id=r.group_id AND m.user_id=?
                  AND (m.id=r.debtor_membership_id OR m.id=r.creditor_membership_id)
                JOIN personal_group_reconciliation_items i ON i.user_id=m.user_id AND i.group_id=r.group_id
                  AND i.source_kind='SETTLEMENT' AND i.source_id=r.id
                WHERE r.id=?
                """, (rs, row) -> new GroupProjectionDtos.SettlementSource(rs.getLong("group_id"),
                rs.getLong("settlement_id")), userId, receiptId);
        if (result.isEmpty()) throw receiptNotFound();
        return result.get(0);
    }

    public ProjectionPreview previewExpense(Long userId, Long expenseId, JsonNode json) {
        requireUser(userId);
        ProjectionRequest request = parseRequest(json, "expense");
        GroupExpense expense = expenses.findById(expenseId).orElseThrow(this::expenseNotFound);
        return access.read(() -> {
            GroupAccess.Access caller = access.access(expense.getGroupId(), userId);
            GroupMembership member = caller.membership();
            if (!participantInExpense(member.getId(), expense))
                throw GroupAccess.permissionDenied("This expense is not part of your group history");
            GroupExpenseRevision current = revisions.findByExpenseIdAndRevision(expenseId, expense.getRevision())
                    .orElseThrow(this::expenseNotFound);
            ExpenseTarget target = resolveExpense(userId, caller.group(), member, expense, current, request, false);
            Map<Long, BigDecimal> previous = existingMovements(userId, "EXPENSE", expenseId);
            Map<Long, BigDecimal> changes = difference(target.movements(), previous);
            return expensePreview(expense, current, target, changes);
        });
    }

    public ProjectionPreview previewSettlement(Long userId, Long receiptId, JsonNode json) {
        requireUser(userId);
        ProjectionRequest request = parseRequest(json, "settlement");
        GroupSettlementReceipt receipt = receipts.findById(receiptId).orElseThrow(this::receiptNotFound);
        return access.read(() -> {
            GroupAccess.Access caller = access.access(receipt.getGroupId(), userId);
            assertSettlementParty(caller.membership(), receipt);
            validateExpenseSourcesImported(userId, receipt);
            SettlementTarget target = resolveSettlement(userId, caller.group(), caller.membership(), receipt,
                    request, false);
            return settlementPreview(receipt, target);
        });
    }

    public GroupProjectionDtos.DraftProjectionPreview previewNewExpense(Long userId,
            com.moneymanager.group.dto.GroupExpenseDtos.ExpensePreview preview, JsonNode posting) {
        requireUser(userId);
        if (!enabled) throw new ApiException(HttpStatus.CONFLICT, ErrorCode.FEATURE_DISABLED,
                "Personal projections are not enabled");
        boolean business = GroupExpense.BUSINESS.equals(preview.expenseKind());
        ProjectionRequest request = parseInlinePosting(posting, business, 0);
        return access.read(() -> {
            GroupAccess.Access caller = access.activeAccess(preview.groupId(), userId);
            if (caller.group().getRevision() != preview.groupRevision())
                throw projectionStale("The group changed. Review the expense again");
            Long businessId = business ? preview.businessClaim().business().businessEntityId() : null;
            Map<Long, BigDecimal> debts = new TreeMap<>();
            if (business) debts.put(-businessId, preview.amount());
            else preview.allocations().forEach(allocation -> {
                if (!Objects.equals(allocation.membershipId(), caller.membership().getId())
                        && allocation.amount().signum() > 0) debts.put(allocation.membershipId(), allocation.amount());
            });
            if (request.moneyAccountId() == null) throw bad("moneyAccountId", "Choose your own active money account");
            BigDecimal ownExpense = business ? ZERO : preview.payerShare();
            if (business && request.expenseCategoryId() != null)
                throw bad("expenseCategoryId", "Business claims are not personal expenses");
            resolveCategory(userId, ownExpense, request.expenseCategoryId(), false);
            Map<String, Long> parties = resolveMappings(userId, preview.groupId(), debts, business, businessId,
                    request.partyMappings(), false);
            Map<Long, BigDecimal> movements = movementAmounts(userId, "PAYER_LINKED", request.moneyAccountId(),
                    preview.amount(), debts, parties, businessId, false, false);
            Account money = lockAccount(userId, request.moneyAccountId(), false);
            validateSufficient(userId, Map.of(money.getId(), money), movements);
            List<PrivateEffect> effects = movements.entrySet().stream().filter(e -> e.getValue().signum() != 0)
                    .map(e -> new PrivateEffect(e.getKey(), e.getValue())).toList();
            return new GroupProjectionDtos.DraftProjectionPreview(preview.groupRevision(), ownExpense,
                    movements.getOrDefault(money.getId(), ZERO), effects,
                    List.of("Only your private ledger is affected; posting checks the group and private accounts again"));
        });
    }

    public ProjectionPreview previewCompensation(Long userId, Long compensationId, JsonNode json) {
        requireUser(userId);
        ProjectionRequest request = parseRequest(json, "compensation");
        return access.read(() -> {
            GroupSettlementCompensation comp = compensations.findById(compensationId)
                    .orElseThrow(this::compensationNotFound);
            GroupSettlementReceipt receipt = receipts.findById(comp.getOriginalReceiptId())
                    .orElseThrow(this::receiptNotFound);
            GroupAccess.Access caller = access.access(receipt.getGroupId(), userId);
            assertSettlementParty(caller.membership(), receipt);
            if (!com.moneymanager.group.entity.GroupSettlement.CONFIRMED.equals(comp.getState()))
                throw projectionSourceRequired("Only a confirmed compensation can be reconciled");
            requireSourceRevision(request, comp.getRevision());
            Head head = findHead(userId, "SETTLEMENT", receipt.getId(), false);
            if (head == null) throw projectionSourceRequired("Import the confirmed settlement before its compensation");
            requireProjectionRevision(request, head);
            requireUnacceptedCompensation(userId, receipt.getId(), compensationId);
            if (!Objects.equals(request.expectedReceiptRevision(), compensationHeadRevision(receipt.getId())))
                throw projectionStale("The confirmed compensation history changed; review it again");
            SettlementTarget target = resolveCompensation(userId, caller.group(), caller.membership(), receipt,
                    comp, request, false);
            List<PrivateEffect> effects = target.movements().entrySet().stream()
                    .filter(e -> !Objects.equals(e.getKey(), target.moneyAccountId()))
                    .map(e -> new PrivateEffect(e.getKey(), e.getValue())).toList();
            return new ProjectionPreview("COMPENSATION", compensationId, comp.getRevision(), "COMPENSATION", ZERO,
                    target.movements().getOrDefault(target.moneyAccountId(), ZERO), effects,
                    List.of("This records only your private side; the confirmed group correction is unchanged"));
        });
    }

    public StoredResponse acceptExpense(Long userId, Long expenseId, String key, JsonNode json) {
        FinancialIdempotencyStore.validateKey(key);
        ProjectionRequest request = parseRequest(json, "expense");
        GroupExpense read = expenses.findById(expenseId).orElseThrow(this::expenseNotFound);
        String fingerprint = idempotency.fingerprint(new ProjectionPayload("group.projection.expense.v1",
                read.getGroupId(), expenseId, request));
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of());
            Optional<StoredResponse> replay = idempotency.replay(userId, key, ACCEPT_EXPENSE, fingerprint);
            if (replay.isPresent()) return replay.get();
            GroupMembership mineRead = memberships.findByGroupIdAndUserId(read.getGroupId(), userId)
                    .orElseThrow(GroupAccess::groupNotFound);
            List<Long> ids = expenseMembershipIds(read);
            GroupAccess.Locked locked = access.lockGroup(actor, read.getGroupId(),
                    append(ids, mineRead.getId()));
            GroupMembership member = locked.membership(mineRead.getId());
            GroupExpense lockedExpense = expenses.lockByIdAndGroupId(expenseId, read.getGroupId())
                    .orElseThrow(this::expenseNotFound);
            requireSourceRevision(request, lockedExpense.getRevision());
            if (!participantInExpense(member.getId(), lockedExpense))
                throw GroupAccess.permissionDenied("This expense is not part of your group history");
            GroupExpenseRevision current = revisions.findByExpenseIdAndRevision(expenseId, lockedExpense.getRevision())
                    .orElseThrow(this::expenseNotFound);
            Head head = lockHead(userId, "EXPENSE", expenseId);
            requireProjectionRevision(request, head);
            ExpenseTarget target = resolveExpense(userId, locked.group(), member, lockedExpense, current,
                    request, true);
            Map<Long, BigDecimal> previous = head == null ? Map.of() : existingMovements(userId, "EXPENSE", expenseId);
            Map<Long, BigDecimal> changes = difference(target.movements(), previous);
            StoredResponse result = postProjection(actor, userId, key, ACCEPT_EXPENSE, fingerprint,
                    lockedExpense.getGroupId(), "EXPENSE", expenseId, lockedExpense.getRevision(),
                    "EXPENSE", 0L, head, changes, target.moneyAccountId(), target.expenseCategory(),
                    target.expenseAmount(), lockedExpense.getAmount(), current.getTransactionDate(),
                    target.mode(), target.partyAccounts(), null);
            markExpenseReconciliation(userId, expenseId, lockedExpense.getRevision());
            return result;
        });
    }

    public StoredResponse acceptSettlement(Long userId, Long receiptId, String key, JsonNode json) {
        FinancialIdempotencyStore.validateKey(key);
        ProjectionRequest request = parseRequest(json, "settlement");
        GroupSettlementReceipt read = receipts.findById(receiptId).orElseThrow(this::receiptNotFound);
        String fingerprint = idempotency.fingerprint(new ProjectionPayload("group.projection.settlement.v1",
                read.getGroupId(), receiptId, request));
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of());
            Optional<StoredResponse> replay = idempotency.replay(userId, key, ACCEPT_SETTLEMENT, fingerprint);
            if (replay.isPresent()) return replay.get();
            GroupSettlementReceipt receipt = receipts.findById(receiptId).orElseThrow(this::receiptNotFound);
            GroupMembership mineRead = memberships.findByGroupIdAndUserId(receipt.getGroupId(), userId)
                    .orElseThrow(GroupAccess::groupNotFound);
            GroupAccess.Locked locked = access.lockGroup(actor, receipt.getGroupId(),
                    append(partyMembershipIds(receipt), mineRead.getId()));
            GroupMembership member = locked.membership(mineRead.getId());
            assertSettlementParty(member, receipt);
            requireSourceRevision(request, 0);
            validateExpenseSourcesImported(userId, receipt);
            Head head = lockHead(userId, "SETTLEMENT", receiptId);
            requireProjectionRevision(request, head);
            long compensationRevision = compensationHeadRevision(receiptId);
            if (request.expectedReceiptRevision() == null || request.expectedReceiptRevision() != compensationRevision)
                throw projectionStale("The confirmed compensation history changed; review it again");
            if (head != null) throw new ApiException(HttpStatus.CONFLICT, ErrorCode.PROJECTION_ALREADY_APPLIED,
                    "This receipt is already imported; accept later compensations separately");
            SettlementTarget target = resolveSettlement(userId, locked.group(), member, receipt, request, true);
            StoredResponse response = postProjection(actor, userId, key, ACCEPT_SETTLEMENT, fingerprint,
                    receipt.getGroupId(), "SETTLEMENT", receiptId, 0, "SETTLEMENT", 0L, null,
                    target.movements(), target.moneyAccountId(), null, ZERO, target.netAmount(),
                    receipt.getTransactionDate(), "SETTLEMENT", target.partyAccounts(), receiptId);
            markReconciliation(userId, receipt.getGroupId(), "SETTLEMENT", receiptId, 0, "SETTLEMENT", "ACCEPTED", null);
            acceptConfirmedCompensations(userId, receipt, response);
            return response;
        });
    }

    public StoredResponse acceptCompensation(Long userId, Long compensationId, String key, JsonNode json) {
        FinancialIdempotencyStore.validateKey(key);
        ProjectionRequest request = parseRequest(json, "compensation");
        GroupSettlementCompensation read = compensations.findById(compensationId)
                .orElseThrow(this::compensationNotFound);
        GroupSettlementReceipt receiptRead = receipts.findById(read.getOriginalReceiptId())
                .orElseThrow(this::receiptNotFound);
        String fingerprint = idempotency.fingerprint(new ProjectionPayload("group.projection.compensation.v1",
                read.getGroupId(), compensationId, request));
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of());
            Optional<StoredResponse> replay = idempotency.replay(userId, key, ACCEPT_COMPENSATION, fingerprint);
            if (replay.isPresent()) return replay.get();
            GroupSettlementCompensation comp = compensations.findById(compensationId)
                    .orElseThrow(this::compensationNotFound);
            GroupSettlementReceipt receipt = receipts.findById(comp.getOriginalReceiptId())
                    .orElseThrow(this::receiptNotFound);
            GroupMembership mineRead = memberships.findByGroupIdAndUserId(receipt.getGroupId(), userId)
                    .orElseThrow(GroupAccess::groupNotFound);
            GroupAccess.Locked locked = access.lockGroup(actor, receipt.getGroupId(),
                    append(partyMembershipIds(receipt), mineRead.getId()));
            GroupMembership member = locked.membership(mineRead.getId());
            assertSettlementParty(member, receipt);
            if (!com.moneymanager.group.entity.GroupSettlement.CONFIRMED.equals(comp.getState()))
                throw projectionSourceRequired("Only a confirmed compensation can be reconciled");
            requireSourceRevision(request, comp.getRevision());
            Head head = lockHead(userId, "SETTLEMENT", receipt.getId());
            if (head == null) throw projectionSourceRequired("Import the confirmed settlement before its compensation");
            requireProjectionRevision(request, head);
            requireUnacceptedCompensation(userId, receipt.getId(), compensationId);
            long compensationHead = compensationHeadRevision(receipt.getId());
            if (request.expectedReceiptRevision() != null && request.expectedReceiptRevision() != compensationHead)
                throw projectionStale("The confirmed compensation history changed; review it again");
            SettlementTarget target = resolveCompensation(userId, locked.group(), member, receipt, comp, request, true);
            long nextProjectionRevision = head.projectionRevision() + 1;
            StoredResponse response = postProjection(actor, userId, key, ACCEPT_COMPENSATION, fingerprint,
                    receipt.getGroupId(), "SETTLEMENT", receipt.getId(), compensationHead, "COMPENSATION",
                    compensationId, head, target.movements(), target.moneyAccountId(), null, ZERO,
                    comp.getAmount(), comp.getTransactionDate(), "COMPENSATION", target.partyAccounts(),
                    receipt.getId());
            markReconciliation(userId, receipt.getGroupId(), "COMPENSATION", compensationId,
                    comp.getRevision(), "COMPENSATION", "ACCEPTED", null);
            return response;
        });
    }

    /** Called inside group expense writes; an explicitly supplied posting rolls back the group write on any failure. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void linkExpenseInGroupTransaction(Long userId, GroupExpense expense, GroupExpenseRevision revision,
                                              JsonNode privatePosting, boolean reversal) {
        Head head = lockHead(userId, "EXPENSE", expense.getId());
        if (privatePosting == null && head == null) return;
        if (privatePosting == null && !reversal && head == null) return;
        if (privatePosting != null && !enabled)
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.FEATURE_DISABLED,
                    "Personal projections are not enabled; retry this group write without myPersonalPosting");
        ProjectionRequest request = privatePosting == null
                ? defaultsForLinkedExpense(userId, expense.getId(), revision.getRevision(), head)
                : parseInlinePosting(privatePosting, GroupExpense.BUSINESS.equals(expense.getExpenseKind()),
                        revision.getRevision());
        GroupMembership member = memberships.findByIdAndGroupId(expense.getAuthorMembershipId(), expense.getGroupId())
                .orElseThrow(this::expenseNotFound);
        ExpenseTarget target = reversal
                ? ExpenseTarget.empty(request.mode() == null ? "PAYER_LINKED" : request.mode())
                : resolveExpense(userId, groups.findById(expense.getGroupId()).orElseThrow(GroupAccess::groupNotFound),
                        member, expense, revision, request, true);
        Map<Long, BigDecimal> previous = head == null ? Map.of() : existingMovements(userId, "EXPENSE", expense.getId());
        Map<Long, BigDecimal> changes = difference(target.movements(), previous);
        ProjectionAck ack = postInlineExpense(userId, expense, revision, head, request, target, changes);
        markExpenseReconciliation(userId, expense.getId(), revision.getRevision());
    }

    /** Writes durable, private candidates in the same transaction as the group event; no acceptance is inferred. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordExpenseRevision(Long groupId, Long expenseId, long revision) {
        jdbc.update("""
                INSERT INTO personal_group_reconciliation_items
                    (user_id, group_id, source_kind, source_id, source_revision, item_kind, status, created_at, updated_at)
                SELECT DISTINCT m.user_id, ?, 'EXPENSE', ?, ?, 'EXPENSE_REVISION', 'AVAILABLE', ?, ?
                FROM group_memberships m
                JOIN group_expenses e ON e.id = ? AND e.group_id = m.group_id
                JOIN group_expense_revisions r ON r.expense_id = e.id AND r.revision = ?
                WHERE m.group_id = ? AND (m.id = r.author_membership_id OR m.id = r.claimant_membership_id
                    OR EXISTS (SELECT 1 FROM group_expense_allocations a
                        WHERE a.expense_id = e.id AND a.revision = r.revision AND a.membership_id = m.id))
                  AND NOT EXISTS (SELECT 1 FROM personal_group_reconciliation_items i
                      WHERE i.user_id = m.user_id AND i.source_kind = 'EXPENSE' AND i.source_id = e.id
                        AND i.item_kind = 'EXPENSE_REVISION' AND i.source_revision = r.revision)
                """, groupId, expenseId, revision, Timestamp.from(Instant.now()), Timestamp.from(Instant.now()),
                expenseId, revision, groupId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordSettlement(GroupSettlementReceipt receipt) {
        if (receipt.getDebtorMembershipId() != null)
            recordReconciliationForMembership(receipt.getGroupId(), "SETTLEMENT", receipt.getId(), 0, "SETTLEMENT",
                    receipt.getDebtorMembershipId());
        if (receipt.getCreditorMembershipId() != null)
            recordReconciliationForMembership(receipt.getGroupId(), "SETTLEMENT", receipt.getId(), 0, "SETTLEMENT",
                    receipt.getCreditorMembershipId());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordCompensation(GroupSettlementCompensation compensation) {
        if (!com.moneymanager.group.entity.GroupSettlement.CONFIRMED.equals(compensation.getState())) return;
        if (compensation.getDebtorMembershipId() != null)
            recordReconciliationForMembership(compensation.getGroupId(), "COMPENSATION", compensation.getId(),
                    compensation.getRevision(), "COMPENSATION", compensation.getDebtorMembershipId());
        if (compensation.getCreditorMembershipId() != null)
            recordReconciliationForMembership(compensation.getGroupId(), "COMPENSATION", compensation.getId(),
                    compensation.getRevision(), "COMPENSATION", compensation.getCreditorMembershipId());
    }

    private void recordReconciliationForMembership(Long groupId, String sourceKind, Long sourceId,
                                                   long sourceRevision, String itemKind, Long membershipId) {
        Long userId = jdbc.query("SELECT user_id FROM group_memberships WHERE id=? AND group_id=?",
                rs -> rs.next() ? rs.getLong(1) : null, membershipId, groupId);
        if (userId == null) throw new IllegalStateException("Settlement party is not in its group");
        markReconciliation(userId, groupId, sourceKind, sourceId, sourceRevision, itemKind, "AVAILABLE", null);
    }

    private StoredResponse postProjection(User actor, Long userId, String key, String operation, String fingerprint,
            Long groupId, String sourceKind, Long sourceId, long sourceRevision, String componentKind,
            Long componentId, Head head, Map<Long, BigDecimal> movements, Long moneyAccountId, Category category,
            BigDecimal expenseAmount, BigDecimal sourceAmount, LocalDate transactionDate, String mode,
            Map<String, Long> partyAccounts, Long receiptId) {
        long projectionRevision = head == null ? 0 : head.projectionRevision() + 1;
        long headId = head == null ? insertHead(userId, groupId, sourceKind, sourceId, projectionRevision,
                sourceRevision) : head.id();
        if (head != null)
            jdbc.update("UPDATE personal_group_projection_heads SET projection_revision=?, accepted_source_revision=?, "
                    + "state='CURRENT', updated_at=? WHERE id=? AND user_id=?",
                    projectionRevision, sourceRevision, Timestamp.from(Instant.now()), headId, userId);
        Map<Long, Account> lockedAccounts = lockAndValidateAccounts(userId, movements, true);
        validateMoneyType(lockedAccounts.get(moneyAccountId));
        validateSufficient(userId, lockedAccounts, movements);
        Instant now = Instant.now();
        FinancialTransaction transaction = null;
        Map<Long, BigDecimal> nonZero = movements.entrySet().stream().filter(e -> e.getValue().signum() != 0)
                .collect(TreeMap::new, (map, e) -> map.put(e.getKey(), e.getValue()), TreeMap::putAll);
        if (!nonZero.isEmpty()) {
            transaction = financialTransaction(actor, nonZero, sourceAmount, transactionDate, componentKind);
            transactions.saveAndFlush(transaction);
            for (Map.Entry<Long, BigDecimal> movement : nonZero.entrySet()) {
                AccountEntry entry = new AccountEntry();
                entry.setUser(actor);
                entry.setTransaction(transaction);
                entry.setAccount(lockedAccounts.get(movement.getKey()));
                entry.setSignedAmount(movement.getValue());
                entry.setRevision(0);
                entry.setEntryKind(EntryKind.POST);
                entry.setEffectiveDate(transactionDate);
                entry.setCreatedAt(now);
                entries.saveAndFlush(entry);
            }
            dependencies.record(userId, transaction.getId(), "PERSONAL_GROUP_PROJECTION",
                    sourceKind + ":" + sourceId + ":" + sourceRevision + ":" + componentKind + ":" + componentId, now);
            if (category != null) categoryHistory.record(userId, transaction.getId(), category.getId(), now);
        }
        jdbc.update("""
                INSERT INTO personal_group_projection_postings
                  (user_id, projection_head_id, source_kind, source_id, source_revision, component_kind, component_id,
                   projection_revision, transaction_id, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, userId, headId, sourceKind, sourceId, sourceRevision, componentKind,
                componentId == null ? projectionRevision : componentId, projectionRevision,
                transaction == null ? null : transaction.getId(), Timestamp.from(now));
        Snapshot previous = latestSnapshot(headId);
        Map<Long, BigDecimal> targetMovements = previous == null ? movements
                : sum(existingMovements(userId, sourceKind, sourceId), movements);
        // The snapshot records the effective account movements after this append, not only the latest delta.
        writeSnapshot(userId, headId, sourceRevision, projectionRevision, mode, moneyAccountId, category,
                expenseAmount, sourceAmount, transactionDate, targetMovements, partyAccounts, now);
        Snapshot snapshot = new Snapshot(headId, projectionRevision, sourceRevision, mode, moneyAccountId,
                category == null ? null : category.getId(), expenseAmount, sourceAmount, transactionDate,
                targetMovements, partyAccounts, transaction == null ? null : transaction.getId());
        if ("EXPENSE".equals(sourceKind)) updateCurrentExpense(userId, headId, snapshot);
        ProjectionAck ack = new ProjectionAck(transaction == null ? headId : transaction.getId(),
                "PERSONAL_GROUP_PROJECTION", headId, projectionRevision, receiptId);
        ApiResponse<ProjectionAck> envelope = ApiResponse.success(ack);
        return idempotency.record(actor, key, operation, fingerprint, HttpStatus.OK.value(), envelope, now);
    }

    private ProjectionAck postInlineExpense(Long userId, GroupExpense expense, GroupExpenseRevision revision,
            Head head, ProjectionRequest request, ExpenseTarget target, Map<Long, BigDecimal> changes) {
        long projectionRevision = head == null ? 0 : head.projectionRevision() + 1;
        long headId = head == null ? insertHead(userId, expense.getGroupId(), "EXPENSE", expense.getId(),
                projectionRevision, revision.getRevision()) : head.id();
        if (head != null)
            jdbc.update("UPDATE personal_group_projection_heads SET projection_revision=?, accepted_source_revision=?, "
                    + "state='CURRENT', updated_at=? WHERE id=? AND user_id=?",
                    projectionRevision, revision.getRevision(), Timestamp.from(Instant.now()), headId, userId);
        Long actorId = jdbc.query("SELECT user_id FROM group_memberships WHERE id=? AND group_id=?",
                rs -> rs.next() ? rs.getLong(1) : null, expense.getAuthorMembershipId(), expense.getGroupId());
        if (actorId == null || !actorId.equals(userId)) throw GroupAccess.permissionDenied("Only the author may link this projection");
        User user = users.findById(userId).orElseThrow(() -> GroupAccess.permissionDenied("Access denied"));
        return insertInlineProjection(userId, expense, revision, projectionRevision, headId, target, changes,
                request, user);
    }

    private ProjectionAck insertInlineProjection(Long userId, GroupExpense expense, GroupExpenseRevision revision,
            long projectionRevision, long headId, ExpenseTarget target, Map<Long, BigDecimal> changes,
            ProjectionRequest request, User owner) {
        Map<Long, Account> lockedAccounts = lockAndValidateAccounts(userId, changes,
                !GroupExpense.REVERSED.equals(revision.getStatus()));
        validateMoneyType(lockedAccounts.get(target.moneyAccountId()));
        validateSufficient(userId, lockedAccounts, changes);
        Instant now = Instant.now();
        FinancialTransaction transaction = null;
        Map<Long, BigDecimal> nonZero = changes.entrySet().stream().filter(e -> e.getValue().signum() != 0)
                .collect(TreeMap::new, (map, e) -> map.put(e.getKey(), e.getValue()), TreeMap::putAll);
        if (!nonZero.isEmpty()) {
            transaction = financialTransaction(owner, nonZero, expense.getAmount(), revision.getTransactionDate(),
                    "EXPENSE");
            transactions.saveAndFlush(transaction);
            for (Map.Entry<Long, BigDecimal> movement : nonZero.entrySet()) {
                AccountEntry entry = new AccountEntry();
                entry.setUser(owner);
                entry.setTransaction(transaction);
                entry.setAccount(lockedAccounts.get(movement.getKey()));
                entry.setSignedAmount(movement.getValue());
                entry.setRevision(0);
                entry.setEntryKind(EntryKind.POST);
                entry.setEffectiveDate(revision.getTransactionDate());
                entry.setCreatedAt(now);
                entries.saveAndFlush(entry);
            }
            dependencies.record(userId, transaction.getId(), "PERSONAL_GROUP_PROJECTION",
                    "EXPENSE:" + expense.getId() + ":" + revision.getRevision() + ":EXPENSE:0", now);
            if (target.expenseCategory() != null)
                categoryHistory.record(userId, transaction.getId(), target.expenseCategory().getId(), now);
        }
        jdbc.update("""
                INSERT INTO personal_group_projection_postings
                  (user_id, projection_head_id, source_kind, source_id, source_revision, component_kind, component_id,
                   projection_revision, transaction_id, created_at) VALUES (?, ?, 'EXPENSE', ?, ?, 'EXPENSE', ?, ?, ?, ?)
                """, userId, headId, expense.getId(), revision.getRevision(), projectionRevision, projectionRevision,
                transaction == null ? null : transaction.getId(), Timestamp.from(now));
        Snapshot previous = latestSnapshot(headId);
        Map<Long, BigDecimal> effective = previous == null ? target.movements()
                : sum(existingMovements(userId, "EXPENSE", expense.getId()), changes);
        writeSnapshot(userId, headId, revision.getRevision(), projectionRevision, target.mode(),
                target.moneyAccountId(), target.expenseCategory(), target.expenseAmount(), expense.getAmount(),
                revision.getTransactionDate(), effective, target.partyAccounts(), now);
        Snapshot snapshot = new Snapshot(headId, projectionRevision, revision.getRevision(), target.mode(),
                target.moneyAccountId(), target.expenseCategory() == null ? null : target.expenseCategory().getId(),
                target.expenseAmount(), expense.getAmount(), revision.getTransactionDate(), effective,
                target.partyAccounts(), transaction == null ? null : transaction.getId());
        updateCurrentExpense(userId, headId, snapshot);
        return new ProjectionAck(headId, "PERSONAL_GROUP_PROJECTION", headId, projectionRevision, null);
    }

    private FinancialTransaction financialTransaction(User user, Map<Long, BigDecimal> movements,
            BigDecimal amount, LocalDate date, String componentKind) {
        FinancialTransaction transaction = new FinancialTransaction();
        transaction.setUser(user);
        transaction.setType("SETTLEMENT".equals(componentKind) || "COMPENSATION".equals(componentKind)
                ? TransactionType.GROUP_SETTLEMENT : TransactionType.GROUP_EXPENSE);
        transaction.setAmount(amount.signum() > 0 ? amount : movements.values().stream()
                .map(BigDecimal::abs).max(BigDecimal::compareTo).orElse(new BigDecimal("0.01")));
        transaction.setTransactionDate(date);
        transaction.setDescription("Group " + ("SETTLEMENT".equals(componentKind) ? "settlement" : "expense")
                + " projection");
        transaction.setStatus(TransactionStatus.POSTED);
        transaction.setIdempotencyKey("GP-" + UUID.randomUUID());
        transaction.setRevision(0);
        Instant now = Instant.now();
        transaction.setCreatedAt(now);
        transaction.setUpdatedAt(now);
        return transaction;
    }

    private void writeSnapshot(Long userId, long headId, long sourceRevision, long projectionRevision, String mode,
            Long moneyAccountId, Category category, BigDecimal expenseAmount, BigDecimal sourceAmount,
            LocalDate date, Map<Long, BigDecimal> movements, Map<String, Long> partyAccounts, Instant now) {
        String serialized = json(movements) + "\n" + json(partyAccounts);
        jdbc.update("""
                INSERT INTO personal_group_projection_snapshots
                  (user_id, projection_head_id, source_revision, projection_revision, mode, money_account_id,
                   expense_category_id, expense_amount, source_amount, transaction_date, party_accounts, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, userId, headId, sourceRevision, projectionRevision, mode, moneyAccountId,
                category == null ? null : category.getId(), expenseAmount, sourceAmount,
                java.sql.Date.valueOf(date), serialized, Timestamp.from(now));
    }

    private ExpenseTarget resolveExpense(Long userId, ExpenseGroup group, GroupMembership member,
            GroupExpense expense, GroupExpenseRevision revision, ProjectionRequest request, boolean lock) {
        boolean business = GroupExpense.BUSINESS.equals(expense.getExpenseKind());
        boolean reversed = GroupExpense.REVERSED.equals(revision.getStatus());
        Map<Long, BigDecimal> debtByMembership = new TreeMap<>();
        BigDecimal expenseAmount = ZERO;
        String mode = request.mode();
        Long moneyAccountId = request.moneyAccountId();
        Long payerId = expense.getAuthorMembershipId();
        Long businessId = expense.getBusinessEntityId();
        if (business) {
            if (!Objects.equals(revision.getClaimantMembershipId(), member.getId()))
                throw GroupAccess.permissionDenied("Only the claimant can link a business claim");
            if (!"BUSINESS_RECEIVABLE_ONLY".equals(mode) && !"PAYER_LINKED".equals(mode))
                throw bad("mode", "Business claims require BUSINESS_RECEIVABLE_ONLY or PAYER_LINKED");
            BigDecimal amount = reversed ? ZERO : revision.getAmount();
            if (amount.signum() > 0) debtByMembership.put(-businessId, amount);
            if ("BUSINESS_RECEIVABLE_ONLY".equals(mode) && moneyAccountId != null)
                throw bad("moneyAccountId", "Business receivable-only projection cannot move a money account");
            if ("PAYER_LINKED".equals(mode) && amount.signum() > 0 && moneyAccountId == null)
                throw bad("moneyAccountId", "Choose your own active money account for a linked claim");
            if (request.expenseCategoryId() != null)
                throw bad("expenseCategoryId", "Business claims are not personal expenses");
        } else {
            List<GroupExpenseAllocation> current = allocations.findByExpenseIdAndRevisionOrderByMembershipIdAsc(
                    expense.getId(), revision.getRevision());
            Map<Long, BigDecimal> shares = new LinkedHashMap<>();
            current.forEach(a -> shares.put(a.getMembershipId(), reversed ? ZERO : a.getAmount()));
            if (Objects.equals(member.getId(), payerId)) {
                if (!"PAYER_LINKED".equals(mode))
                    throw bad("mode", "The payer must use PAYER_LINKED");
                BigDecimal ownShare = shares.getOrDefault(member.getId(), ZERO);
                expenseAmount = ownShare;
                for (Map.Entry<Long, BigDecimal> share : shares.entrySet())
                    if (!share.getKey().equals(member.getId()) && share.getValue().signum() > 0)
                        debtByMembership.put(share.getKey(), share.getValue());
                if (!reversed && moneyAccountId == null)
                    throw bad("moneyAccountId", "Choose your own active money account");
            } else {
                if (!"PARTICIPANT_SHARE".equals(mode))
                    throw bad("mode", "A nonpayer must use PARTICIPANT_SHARE");
                if (moneyAccountId != null)
                    throw bad("moneyAccountId", "A participant share does not move your money account");
                BigDecimal ownShare = shares.get(member.getId());
                if (ownShare == null) throw GroupAccess.permissionDenied("You do not have a share in this expense revision");
                expenseAmount = ownShare;
                if (ownShare.signum() > 0) debtByMembership.put(payerId, ownShare.negate());
            }
        }
        Map<String, Long> partyAccounts = resolveMappings(userId, group.getId(), debtByMembership, business,
                businessId, request.partyMappings(), lock);
        Map<Long, BigDecimal> movements = movementAmounts(userId, mode, moneyAccountId,
                business ? revision.getAmount() : expense.getAmount(), debtByMembership, partyAccounts, businessId,
                lock, reversed);
        if (lock) lockAndValidateAccounts(userId, movements, !reversed);
        Category category = resolveCategory(userId, expenseAmount, request.expenseCategoryId(), lock);
        if (reversed) {
            Snapshot previous = snapshotFor(userId, "EXPENSE", expense.getId());
            if (previous != null) return ExpenseTarget.empty(previous.mode());
        }
        return new ExpenseTarget(mode, moneyAccountId, category, expenseAmount, movements, partyAccounts);
    }

    private SettlementTarget resolveSettlement(Long userId, ExpenseGroup group, GroupMembership member,
            GroupSettlementReceipt receipt, ProjectionRequest request, boolean lock) {
        boolean business = receipt.getBusinessEntityId() != null;
        Long personParty;
        boolean ownerDebtor;
        if (business) {
            Long employeeId = receipt.getDebtorMembershipId() != null
                    ? receipt.getDebtorMembershipId() : receipt.getCreditorMembershipId();
            if (!member.getId().equals(employeeId))
                throw GroupAccess.permissionDenied("Only the employee can reconcile a business reimbursement");
            personParty = -receipt.getBusinessEntityId();
            ownerDebtor = Objects.equals(receipt.getDebtorMembershipId(), member.getId());
        } else {
            if (!Objects.equals(receipt.getDebtorMembershipId(), member.getId())
                    && !Objects.equals(receipt.getCreditorMembershipId(), member.getId()))
                throw GroupAccess.permissionDenied("This receipt is not part of your group history");
            personParty = Objects.equals(receipt.getDebtorMembershipId(), member.getId())
                    ? receipt.getCreditorMembershipId() : receipt.getDebtorMembershipId();
            ownerDebtor = Objects.equals(receipt.getDebtorMembershipId(), member.getId());
        }
        BigDecimal net = receipt.getAmount().subtract(confirmedCompensationTotal(receipt.getId()));
        if (net.signum() < 0) throw new IllegalStateException("Confirmed compensation total exceeds receipt");
        Map<Long, BigDecimal> debt = net.signum() == 0 ? Map.of()
                : Map.of(personParty, ownerDebtor ? net : net.negate());
        Map<String, Long> partyAccounts = resolveMappings(userId, group.getId(), debt, business,
                receipt.getBusinessEntityId(), request.partyMappings(), lock);
        Long money = request.moneyAccountId();
        if (net.signum() > 0 && money == null)
            throw bad("moneyAccountId", "Choose your own active money account to reconcile the payment");
        if (net.signum() == 0 && money != null)
            throw bad("moneyAccountId", "A fully compensated receipt has no net money movement");
        Map<Long, BigDecimal> movement = net.signum() == 0 ? Map.of()
                : movementAmounts(userId, "SETTLEMENT", money, net, debt, partyAccounts,
                        receipt.getBusinessEntityId(), lock, false);
        if (!movement.isEmpty()) movement.put(money, ownerDebtor ? net.negate() : net);
        if (lock) lockAndValidateAccounts(userId, movement, true);
        return new SettlementTarget(net, money, movement, partyAccounts, ownerDebtor);
    }

    private SettlementTarget resolveCompensation(Long userId, ExpenseGroup group, GroupMembership member,
            GroupSettlementReceipt receipt, GroupSettlementCompensation comp, ProjectionRequest request,
            boolean lock) {
        boolean business = receipt.getBusinessEntityId() != null;
        Long employeeId = receipt.getDebtorMembershipId() == null
                ? receipt.getCreditorMembershipId() : receipt.getDebtorMembershipId();
        if (business && !Objects.equals(employeeId, member.getId()))
            throw GroupAccess.permissionDenied("Only the employee can reconcile a business compensation");
        if (!business && !Objects.equals(member.getId(), receipt.getDebtorMembershipId())
                && !Objects.equals(member.getId(), receipt.getCreditorMembershipId()))
            throw GroupAccess.permissionDenied("This compensation is not part of your group history");
        boolean ownerDebtor = Objects.equals(receipt.getDebtorMembershipId(), member.getId());
        Long counterpart = receipt.getBusinessEntityId() != null ? -receipt.getBusinessEntityId()
                : Objects.equals(receipt.getDebtorMembershipId(), member.getId())
                    ? receipt.getCreditorMembershipId() : receipt.getDebtorMembershipId();
        Map<Long, BigDecimal> debt = Map.of(counterpart, ownerDebtor ? comp.getAmount().negate() : comp.getAmount());
        Map<String, Long> parties = resolveMappings(userId, receipt.getGroupId(), debt, business,
                receipt.getBusinessEntityId(), request.partyMappings(), lock);
        Long money = request.moneyAccountId();
        if (money == null) throw bad("moneyAccountId", "Choose your own active money account");
        Map<Long, BigDecimal> movements = movementAmounts(userId, "COMPENSATION", money,
                comp.getAmount(), debt, parties, receipt.getBusinessEntityId(), lock, false);
        movements.put(money, ownerDebtor ? comp.getAmount() : comp.getAmount().negate());
        if (lock) lockAndValidateAccounts(userId, movements, true);
        return new SettlementTarget(comp.getAmount(), money, movements, parties, ownerDebtor);
    }

    private Map<Long, BigDecimal> movementAmounts(Long userId, String mode, Long moneyAccountId,
            BigDecimal gross, Map<Long, BigDecimal> debts, Map<String, Long> partyAccounts, Long businessId,
            boolean lock, boolean reversal) {
        Map<Long, BigDecimal> movements = new TreeMap<>();
        if (moneyAccountId != null) {
            Account money = lockAccount(userId, moneyAccountId, false);
            validateMoneyType(money);
            if (!reversal && money.getStatus() != AccountStatus.ACTIVE)
                throw new ApiException(HttpStatus.CONFLICT, ErrorCode.ACCOUNT_ARCHIVED,
                        "The selected money account is archived");
        }
        if ("PAYER_LINKED".equals(mode) && moneyAccountId != null && gross.signum() > 0)
            movements.put(moneyAccountId, gross.negate());
        debts.forEach((party, amount) -> {
            String key = party < 0 ? "BUSINESS:" + -party : "MEMBER:" + party;
            Long accountId = partyAccounts.get(key);
            if (accountId == null) throw projectionSourceRequired("Choose a private person account for each required party");
            movements.merge(accountId, amount, BigDecimal::add);
        });
        return movements;
    }

    private Map<String, Long> resolveMappings(Long userId, Long groupId, Map<Long, BigDecimal> debtByMembership,
            boolean business, Long businessId, List<PartyMapping> requested, boolean lock) {
        Set<String> needed = new LinkedHashSet<>();
        for (Long key : debtByMembership.keySet())
            if (debtByMembership.get(key).signum() != 0)
                needed.add(key < 0 ? "BUSINESS:" + -key : "MEMBER:" + key);
        Map<String, Long> result = new LinkedHashMap<>();
        Map<String, Long> requestedByParty = new LinkedHashMap<>();
        for (PartyMapping mapping : requested) {
            String partyKey;
            if ("MEMBER".equals(mapping.partyKind()) && mapping.membershipId() != null)
                partyKey = "MEMBER:" + mapping.membershipId();
            else if ("BUSINESS".equals(mapping.partyKind()) && mapping.membershipId() == null && businessId != null)
                partyKey = "BUSINESS:" + businessId;
            else throw bad("partyMappings", "Party mapping must identify a group member or this group's business");
            if (requestedByParty.putIfAbsent(partyKey, mapping.personAccountId()) != null)
                throw bad("partyMappings", "Each group party can be mapped once");
        }
        if (!needed.containsAll(requestedByParty.keySet()))
            throw bad("partyMappings", "Do not include mappings for unrelated parties");
        for (String key : needed.stream().sorted().toList()) {
            String[] parts = key.split(":");
            String kind = parts[0];
            Long partyId = Long.valueOf(parts[1]);
            Long requestedAccount = requestedByParty.get(key);
            Long existing = jdbc.query("""
                    SELECT person_account_id FROM personal_group_party_mappings
                    WHERE user_id=? AND group_id=? AND party_kind=?
                      AND ((?='MEMBER' AND membership_id=?) OR (?='BUSINESS' AND business_entity_id=?))
                    """, rs -> rs.next() ? rs.getLong(1) : null, userId, groupId, kind, kind, kind.equals("MEMBER") ? partyId : 0L,
                    kind, kind.equals("BUSINESS") ? partyId : 0L);
            Long selected = existing == null ? requestedAccount : existing;
            if (selected == null)
                throw projectionSourceRequired("Choose a private person account for each required party");
            if (existing != null && requestedAccount != null && !existing.equals(requestedAccount))
                throw new ApiException(HttpStatus.CONFLICT, ErrorCode.PROJECTION_ALREADY_APPLIED,
                        "A private party mapping is already set and cannot be replaced");
            Account account = accounts.findByIdAndUserId(selected, userId).orElseThrow(() ->
                    new ApiException(HttpStatus.NOT_FOUND, ErrorCode.ACCOUNT_NOT_FOUND, "Private account not found"));
            if (account.getAccountGroup() != AccountGroup.PERSON)
                throw bad("partyMappings", "Mapped account must be a PERSON account");
            if (account.getStatus() != AccountStatus.ACTIVE)
                throw new ApiException(HttpStatus.CONFLICT, ErrorCode.ACCOUNT_ARCHIVED,
                        "The selected PERSON account is archived; choose an active account");
            if (existing == null && lock) {
                jdbc.update("""
                        INSERT INTO personal_group_party_mappings
                          (user_id, group_id, party_kind, membership_id, business_entity_id, person_account_id, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?)
                        """, userId, groupId, kind, kind.equals("MEMBER") ? partyId : null,
                        kind.equals("BUSINESS") ? partyId : null, selected, Timestamp.from(Instant.now()));
            }
            result.put(key, selected);
        }
        return result;
    }

    private Category resolveCategory(Long userId, BigDecimal amount, Long requested, boolean lock) {
        if (amount.signum() == 0) {
            if (requested != null) throw bad("expenseCategoryId", "An expense category is not used for a zero share");
            return null;
        }
        if (requested == null) throw bad("expenseCategoryId", "Choose your own active expense category");
        Category category = (lock ? categories.findLockedByIdAndUserId(requested, userId)
                : categories.findByIdAndUserId(requested, userId)).orElseThrow(() ->
                new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_CATEGORY, "Invalid personal expense category"));
        if (category.getStatus() != CategoryStatus.ACTIVE || category.getType() != CategoryType.EXPENSE)
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.CATEGORY_TYPE_MISMATCH,
                    "Choose an active expense category that you own");
        return category;
    }

    private Map<Long, Account> lockAndValidateAccounts(Long userId, Map<Long, BigDecimal> movements, boolean active) {
        Map<Long, Account> result = new LinkedHashMap<>();
        for (Long id : movements.keySet().stream().sorted().toList()) {
            Account account = accounts.findLockedByIdAndUserId(id, userId).orElseThrow(() ->
                    new ApiException(HttpStatus.NOT_FOUND, ErrorCode.ACCOUNT_NOT_FOUND, "Private account not found"));
            if (account.getAccountGroup() != AccountGroup.MONEY && account.getAccountGroup() != AccountGroup.PERSON)
                throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_PERSONAL_COMPONENT,
                        "A projection may use only owned MONEY and PERSON accounts");
            if (active && account.getStatus() != AccountStatus.ACTIVE)
                throw new ApiException(HttpStatus.CONFLICT, ErrorCode.ACCOUNT_ARCHIVED,
                        "A selected private account is archived");
            result.put(id, account);
        }
        return result;
    }

    private Account lockAccount(Long userId, Long id, boolean lock) {
        return (lock ? accounts.findLockedByIdAndUserId(id, userId) : accounts.findByIdAndUserId(id, userId))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, ErrorCode.ACCOUNT_NOT_FOUND,
                        "Private account not found"));
    }

    private void validateMoneyType(Account account) {
        if (account != null && account.getAccountGroup() != AccountGroup.MONEY)
            throw bad("moneyAccountId", "Choose your own MONEY account");
    }

    private void validateSufficient(Long userId, Map<Long, Account> locked, Map<Long, BigDecimal> movements) {
        for (Map.Entry<Long, BigDecimal> movement : movements.entrySet()) {
            Account account = locked.get(movement.getKey());
            if (account != null && account.getAccountGroup() == AccountGroup.MONEY && movement.getValue().signum() < 0
                    && balances.balance(userId, account).add(movement.getValue()).signum() < 0)
                throw new ApiException(HttpStatus.CONFLICT, ErrorCode.INSUFFICIENT_BALANCE,
                        "Insufficient balance in the selected personal money account");
        }
    }

    private void assertSettlementParty(GroupMembership member, GroupSettlementReceipt receipt) {
        if (receipt.getBusinessEntityId() != null) {
            Long employee = receipt.getDebtorMembershipId() == null ? receipt.getCreditorMembershipId()
                    : receipt.getDebtorMembershipId();
            if (!Objects.equals(member.getId(), employee))
                throw GroupAccess.permissionDenied("Only the employee can reconcile a business settlement");
        } else if (!Objects.equals(member.getId(), receipt.getDebtorMembershipId())
                && !Objects.equals(member.getId(), receipt.getCreditorMembershipId())) {
            throw GroupAccess.permissionDenied("This receipt is not part of your group history");
        }
    }

    private void validateExpenseSourcesImported(Long userId, GroupSettlementReceipt receipt) {
        List<GroupSettlementReceiptAllocation> lines = receiptAllocations.findByReceiptIdOrderByLineNumberAsc(receipt.getId());
        List<Long> sourceEvents = lines.stream().map(GroupSettlementReceiptAllocation::getSourceEventId).distinct().toList();
        if (sourceEvents.isEmpty()) throw projectionSourceRequired("The receipt has no importable source events");
        for (var event : events.findAllById(sourceEvents)) {
            if (event.getExpenseId() == null) continue;
            GroupExpense expense = expenses.findById(event.getExpenseId()).orElse(null);
            if (expense == null) continue;
            Head head = findHead(userId, "EXPENSE", expense.getId(), false);
            if (head == null || head.acceptedSourceRevision() != expense.getRevision())
                throw projectionSourceRequired("Accept the latest related expense revision before importing this receipt");
        }
    }

    private void acceptConfirmedCompensations(Long userId, GroupSettlementReceipt receipt, StoredResponse ignored) {
        List<GroupSettlementCompensation> confirmed = compensations.findByOriginalReceiptIdOrderByIdAsc(receipt.getId())
                .stream().filter(c -> com.moneymanager.group.entity.GroupSettlement.CONFIRMED.equals(c.getState())).toList();
        long headRevision = compensationHeadRevision(receipt.getId());
        if (confirmed.size() != headRevision)
            throw projectionStale("The compensation history changed while accepting the receipt");
        for (GroupSettlementCompensation comp : confirmed)
            markReconciliation(userId, receipt.getGroupId(), "COMPENSATION", comp.getId(), comp.getRevision(),
                    "COMPENSATION", "ACCEPTED", null);
    }

    private BigDecimal confirmedCompensationTotal(Long receiptId) {
        return compensations.findByOriginalReceiptIdOrderByIdAsc(receiptId).stream()
                .filter(c -> com.moneymanager.group.entity.GroupSettlement.CONFIRMED.equals(c.getState()))
                .map(GroupSettlementCompensation::getAmount).reduce(ZERO, BigDecimal::add);
    }

    private long compensationHeadRevision(Long receiptId) {
        Long result = jdbc.query("SELECT revision FROM group_receipt_compensation_heads WHERE receipt_id=?",
                rs -> rs.next() ? rs.getLong(1) : null, receiptId);
        return result == null ? 0 : result;
    }

    private Head lockHead(Long userId, String kind, Long id) {
        return jdbc.query("SELECT id, projection_revision, accepted_source_revision, state "
                + "FROM personal_group_projection_heads WHERE user_id=? AND source_kind=? AND source_id=? FOR UPDATE",
                HEAD_MAPPER, userId, kind, id).stream().findFirst().orElse(null);
    }

    private Head findHead(Long userId, String kind, Long id, boolean lock) {
        String sql = "SELECT id, projection_revision, accepted_source_revision, state FROM personal_group_projection_heads "
                + "WHERE user_id=? AND source_kind=? AND source_id=?" + (lock ? " FOR UPDATE" : "");
        return jdbc.query(sql, HEAD_MAPPER, userId, kind, id).stream().findFirst().orElse(null);
    }

    private long insertHead(Long userId, Long groupId, String kind, Long sourceId, long projectionRevision,
                            long sourceRevision) {
        jdbc.update("""
                INSERT INTO personal_group_projection_heads
                  (user_id, group_id, source_kind, source_id, projection_revision, accepted_source_revision, state, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, 'CURRENT', ?)
                """, userId, groupId, kind, sourceId, projectionRevision, sourceRevision,
                Timestamp.from(Instant.now()));
        return jdbc.queryForObject("SELECT id FROM personal_group_projection_heads WHERE user_id=? AND source_kind=? AND source_id=?",
                Long.class, userId, kind, sourceId);
    }

    private Snapshot latestSnapshot(long headId) {
        return jdbc.query("""
                SELECT id, projection_revision, source_revision, mode, money_account_id, expense_category_id,
                       expense_amount, source_amount, transaction_date, party_accounts
                FROM personal_group_projection_snapshots WHERE projection_head_id=? ORDER BY projection_revision DESC LIMIT 1
                """, rs -> rs.next() ? new Snapshot(headId, rs.getLong("projection_revision"),
                rs.getLong("source_revision"), rs.getString("mode"), nullableLong(rs, "money_account_id"),
                nullableLong(rs, "expense_category_id"), rs.getBigDecimal("expense_amount"),
                rs.getBigDecimal("source_amount"), rs.getDate("transaction_date").toLocalDate(),
                movementJson(rs.getString("party_accounts")), partyJson(rs.getString("party_accounts")), null) : null,
                headId);
    }

    private Snapshot snapshotFor(Long userId, String kind, Long sourceId) {
        Head head = findHead(userId, kind, sourceId, false);
        return head == null ? null : latestSnapshot(head.id());
    }

    private Map<Long, BigDecimal> existingMovements(Long userId, String kind, Long sourceId) {
        Snapshot snapshot = snapshotFor(userId, kind, sourceId);
        return snapshot == null ? Map.of() : snapshot.movements();
    }

    private Map<Long, BigDecimal> movementJson(String text) {
        try {
            String json = text.split("\n", 2)[0];
            JsonNode node = mapper.readTree(json);
            Map<Long, BigDecimal> result = new TreeMap<>();
            node.properties().forEach(entry -> result.put(Long.valueOf(entry.getKey()), entry.getValue().decimalValue()));
            return result;
        } catch (RuntimeException error) {
            throw new IllegalStateException("Private projection snapshot is invalid", error);
        }
    }

    private Map<String, Long> partyJson(String text) {
        try {
            String[] parts = text.split("\n", 2);
            if (parts.length < 2) return Map.of();
            JsonNode node = mapper.readTree(parts[1]);
            Map<String, Long> result = new LinkedHashMap<>();
            node.properties().forEach(entry -> result.put(entry.getKey(), entry.getValue().longValue()));
            return result;
        } catch (RuntimeException error) {
            throw new IllegalStateException("Private projection snapshot is invalid", error);
        }
    }

    private void updateCurrentExpense(Long userId, Long headId, Snapshot snapshot) {
        if (snapshot.expenseAmount().signum() == 0) {
            jdbc.update("DELETE FROM personal_group_projection_expenses WHERE projection_head_id=? AND user_id=?",
                    headId, userId);
            return;
        }
        Long snapshotId = jdbc.queryForObject("SELECT id FROM personal_group_projection_snapshots "
                + "WHERE projection_head_id=? AND projection_revision=?", Long.class, headId,
                snapshot.projectionRevision());
        int updated = jdbc.update("UPDATE personal_group_projection_expenses SET snapshot_id=?, category_id=?, amount=?, expense_date=? "
                + "WHERE projection_head_id=? AND user_id=?", snapshotId, snapshot.categoryId(),
                snapshot.expenseAmount(), java.sql.Date.valueOf(snapshot.date()), headId, userId);
        if (updated == 0) {
            jdbc.update("""
                    INSERT INTO personal_group_projection_expenses
                      (projection_head_id, user_id, snapshot_id, category_id, amount, expense_date)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, headId, userId, snapshotId, snapshot.categoryId(),
                    snapshot.expenseAmount(), java.sql.Date.valueOf(snapshot.date()));
        }
    }

    private ProjectionRequest defaultsForLinkedExpense(Long userId, Long expenseId, long revision, Head head) {
        Snapshot snapshot = latestSnapshot(head.id());
        return new ProjectionRequest(revision, head.projectionRevision(), snapshot.mode(), snapshot.categoryId(),
                snapshot.moneyAccountId(), List.of(), null);
    }

    private ProjectionRequest parseInlinePosting(JsonNode json, boolean business, long revision) {
        Map<String, JsonNode> fields = fields(json, Set.of("moneyAccountId", "expenseCategoryId", "partyMappings"));
        Long money = optionalId(fields.get("moneyAccountId"), "moneyAccountId");
        Long category = optionalId(fields.get("expenseCategoryId"), "expenseCategoryId");
        List<PartyMapping> mappings = parseMappings(fields.get("partyMappings"));
        String mode = business
                ? money == null ? "BUSINESS_RECEIVABLE_ONLY" : "PAYER_LINKED" : "PAYER_LINKED";
        return new ProjectionRequest(revision, null, mode, category, money, mappings, null);
    }

    private ProjectionRequest parseRequest(JsonNode json, String operation) {
        Set<String> allowed = operation.equals("expense")
                ? Set.of("expectedSourceRevision", "expectedProjectionRevision", "mode", "expenseCategoryId",
                        "moneyAccountId", "partyMappings")
                : operation.equals("settlement")
                    ? Set.of("expectedSourceRevision", "expectedReceiptRevision", "expectedProjectionRevision",
                            "moneyAccountId", "partyMappings")
                    : Set.of("expectedSourceRevision", "expectedProjectionRevision", "expectedReceiptRevision",
                            "moneyAccountId", "partyMappings");
        Map<String, JsonNode> fields = fields(json, allowed);
        Long source = requiredRevision(fields.get("expectedSourceRevision"), "expectedSourceRevision");
        Long projection = nullableRevision(fields.get("expectedProjectionRevision"), "expectedProjectionRevision");
        Long receiptRevision = operation.equals("expense") ? null
                : requiredRevision(fields.get("expectedReceiptRevision"), "expectedReceiptRevision");
        String mode = operation.equals("expense") ? requiredText(fields.get("mode"), "mode") : null;
        Long category = optionalId(fields.get("expenseCategoryId"), "expenseCategoryId");
        Long money = optionalId(fields.get("moneyAccountId"), "moneyAccountId");
        List<PartyMapping> mappings = parseMappings(fields.get("partyMappings"));
        return new ProjectionRequest(source, projection, mode, category, money, mappings, receiptRevision);
    }

    private Map<String, JsonNode> fields(JsonNode json, Set<String> allowed) {
        if (json == null || !json.isObject()) throw bad("body", "Request body must be an object");
        Map<String, JsonNode> result = new HashMap<>();
        json.properties().forEach(entry -> {
            if (!allowed.contains(entry.getKey())) throw bad(entry.getKey(), "Field is not accepted");
            result.put(entry.getKey(), entry.getValue());
        });
        return result;
    }

    private List<PartyMapping> parseMappings(JsonNode node) {
        if (node == null || node.isNull()) return List.of();
        if (!node.isArray() || node.size() > 50) throw bad("partyMappings", "Mappings must be an array of at most 50 items");
        List<PartyMapping> mappings = new ArrayList<>();
        for (int i = 0; i < node.size(); i++) {
            int index = i;
            JsonNode item = node.get(i);
            if (!item.isObject()) throw bad("partyMappings[" + i + "]", "Mapping must be an object");
            Set<String> allowed = Set.of("partyKind", "membershipId", "personAccountId");
            item.properties().forEach(field -> {
                if (!allowed.contains(field.getKey()))
                    throw bad("partyMappings[" + index + "]." + field.getKey(), "Field is not accepted");
            });
            mappings.add(new PartyMapping(requiredText(item.get("partyKind"), "partyMappings[" + i + "].partyKind"),
                    optionalId(item.get("membershipId"), "partyMappings[" + i + "].membershipId"),
                    requiredId(item.get("personAccountId"), "partyMappings[" + i + "].personAccountId")));
        }
        return mappings;
    }

    private Long requiredRevision(JsonNode node, String field) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToLong() || node.longValue() < 0)
            throw bad(field, "A non-negative integer revision is required");
        return node.longValue();
    }

    private Long nullableRevision(JsonNode node, String field) {
        if (node == null) throw bad(field, "Field must be present; use null for the first projection");
        if (node.isNull()) return null;
        return requiredRevision(node, field);
    }

    private String requiredText(JsonNode node, String field) {
        if (node == null || !node.isString() || node.stringValue().isBlank()) throw bad(field, "A non-empty string is required");
        return node.stringValue().strip();
    }

    private Long requiredId(JsonNode node, String field) {
        Long value = optionalId(node, field);
        if (value == null) throw bad(field, "A positive integer identifier is required");
        return value;
    }

    private Long optionalId(JsonNode node, String field) {
        if (node == null || node.isNull()) return null;
        if (!node.isIntegralNumber() || !node.canConvertToLong() || node.longValue() < 1)
            throw bad(field, "A positive integer identifier is required");
        return node.longValue();
    }

    private void requireSourceRevision(ProjectionRequest request, long revision) {
        if (request.expectedSourceRevision() == null || request.expectedSourceRevision() != revision)
            throw projectionStale("The group source changed. Review the latest source and try again");
    }

    private void requireProjectionRevision(ProjectionRequest request, Head head) {
        if ((head == null && request.expectedProjectionRevision() != null)
                || (head != null && !Objects.equals(request.expectedProjectionRevision(), head.projectionRevision())))
            throw projectionStale("Your private projection changed. Reload and review it again");
    }

    private void markExpenseReconciliation(Long userId, Long expenseId, long revision) {
        jdbc.update("UPDATE personal_group_reconciliation_items SET status='SUPERSEDED', updated_at=? "
                + "WHERE user_id=? AND source_kind='EXPENSE' AND source_id=? AND item_kind='EXPENSE_REVISION' "
                + "AND source_revision < ? AND status IN ('AVAILABLE','REVIEW_REQUIRED','AWAITING_ACCOUNT')",
                Timestamp.from(Instant.now()), userId, expenseId, revision);
        jdbc.update("UPDATE personal_group_reconciliation_items SET status='ACCEPTED', private_error=NULL, updated_at=? "
                + "WHERE user_id=? AND source_kind='EXPENSE' AND source_id=? AND item_kind='EXPENSE_REVISION' "
                + "AND source_revision=?", Timestamp.from(Instant.now()), userId, expenseId, revision);
    }

    private void markReconciliation(Long userId, Long groupId, String sourceKind, Long sourceId, long revision,
            String itemKind, String status, String error) {
        int updated = jdbc.update("UPDATE personal_group_reconciliation_items SET status=?, private_error=?, updated_at=? "
                + "WHERE user_id=? AND source_kind=? AND source_id=? AND item_kind=? AND source_revision=?",
                status, error, Timestamp.from(Instant.now()), userId, sourceKind, sourceId, itemKind, revision);
        if (updated == 0) {
            jdbc.update("""
                    INSERT INTO personal_group_reconciliation_items
                      (user_id, group_id, source_kind, source_id, source_revision, item_kind, status, private_error,
                       created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, userId, groupId, sourceKind, sourceId, revision, itemKind, status, error,
                    Timestamp.from(Instant.now()), Timestamp.from(Instant.now()));
        }
    }

    private ProjectionPreview expensePreview(GroupExpense expense, GroupExpenseRevision revision, ExpenseTarget target,
                                             Map<Long, BigDecimal> delta) {
        List<PrivateEffect> effects = new ArrayList<>();
        delta.forEach((account, amount) -> {
            if (amount.signum() != 0) effects.add(new PrivateEffect(account, amount));
        });
        BigDecimal money = ZERO;
        if (target.moneyAccountId() != null) money = delta.getOrDefault(target.moneyAccountId(), ZERO);
        return new ProjectionPreview("EXPENSE", expense.getId(), revision.getRevision(), target.mode(),
                target.expenseAmount(), money, effects, List.of("Only your private ledger is affected; group totals are unchanged"));
    }

    private ProjectionPreview settlementPreview(GroupSettlementReceipt receipt, SettlementTarget target) {
        List<PrivateEffect> effects = target.movements().entrySet().stream()
                .filter(e -> !Objects.equals(e.getKey(), target.moneyAccountId()))
                .map(e -> new PrivateEffect(e.getKey(), e.getValue())).toList();
        BigDecimal money = target.moneyAccountId() == null ? ZERO
                : target.movements().getOrDefault(target.moneyAccountId(), ZERO);
        return new ProjectionPreview("SETTLEMENT", receipt.getId(), 0, "SETTLEMENT", ZERO, money, effects,
                List.of("The group receipt remains confirmed independently; this records only your private side"));
    }

    private List<Long> expenseMembershipIds(GroupExpense expense) {
        Set<Long> ids = new LinkedHashSet<>();
        ids.add(expense.getAuthorMembershipId());
        if (expense.getClaimantMembershipId() != null) ids.add(expense.getClaimantMembershipId());
        jdbc.query("SELECT DISTINCT membership_id FROM group_expense_allocations WHERE expense_id=? ORDER BY membership_id",
                rs -> { ids.add(rs.getLong(1)); }, expense.getId());
        return ids.stream().sorted().toList();
    }

    private List<Long> partyMembershipIds(GroupSettlementReceipt receipt) {
        return java.util.stream.Stream.of(receipt.getDebtorMembershipId(), receipt.getCreditorMembershipId())
                .filter(Objects::nonNull).distinct().sorted().toList();
    }

    private boolean participantInExpense(Long membershipId, GroupExpense expense) {
        if (Objects.equals(membershipId, expense.getAuthorMembershipId())
                || Objects.equals(membershipId, expense.getClaimantMembershipId())) return true;
        return allocations.existsByExpenseIdAndMembershipId(expense.getId(), membershipId);
    }

    private List<Long> append(List<Long> values, Long extra) {
        List<Long> result = new ArrayList<>(values);
        result.add(extra);
        return result;
    }

    private Map<Long, BigDecimal> difference(Map<Long, BigDecimal> target, Map<Long, BigDecimal> previous) {
        Map<Long, BigDecimal> result = new TreeMap<>();
        previous.forEach((id, amount) -> result.merge(id, amount.negate(), BigDecimal::add));
        target.forEach((id, amount) -> result.merge(id, amount, BigDecimal::add));
        result.entrySet().removeIf(entry -> entry.getValue().signum() == 0);
        return result;
    }

    private Map<Long, BigDecimal> sum(Map<Long, BigDecimal> first, Map<Long, BigDecimal> second) {
        Map<Long, BigDecimal> result = new TreeMap<>(first);
        second.forEach((id, amount) -> result.merge(id, amount, BigDecimal::add));
        result.entrySet().removeIf(entry -> entry.getValue().signum() == 0);
        return result;
    }

    private String json(Object value) {
        return mapper.writeValueAsString(value);
    }

    private List<SourceKey> distinctSources(List<SourceKey> keys) {
        return keys.stream().filter(key -> key.id() != null).distinct().toList();
    }

    private String sourcePredicate(List<SourceKey> keys) {
        return String.join(" OR ", keys.stream().map(key -> "(source_kind=? AND source_id=?)").toList());
    }

    private Object[] sourceArguments(Long userId, List<SourceKey> keys) {
        List<Object> arguments = new ArrayList<>();
        arguments.add(userId);
        keys.forEach(key -> { arguments.add(key.kind()); arguments.add(key.id()); });
        return arguments.toArray();
    }

    private Map<SourceKey, List<Long>> transactionIds(Long userId, List<SourceKey> sources) {
        List<SourceKey> keys = distinctSources(sources);
        Map<SourceKey, List<Long>> result = new HashMap<>();
        if (keys.isEmpty()) return result;
        jdbc.query("SELECT DISTINCT source_kind, source_id, transaction_id FROM personal_group_projection_postings "
                        + "WHERE user_id=? AND (" + sourcePredicate(keys) + ") AND transaction_id IS NOT NULL "
                        + "ORDER BY source_kind, source_id, transaction_id",
                rs -> {
                    result.computeIfAbsent(new SourceKey(rs.getString("source_kind"), rs.getLong("source_id")),
                            ignored -> new ArrayList<>()).add(rs.getLong("transaction_id"));
                }, sourceArguments(userId, keys));
        return result;
    }

    private Map<SourceKey, List<PendingItem>> pendingItems(Long userId, List<SourceKey> sources) {
        List<SourceKey> keys = distinctSources(sources);
        Map<SourceKey, List<PendingItem>> result = new HashMap<>();
        if (keys.isEmpty()) return result;
        jdbc.query("SELECT source_kind, item_kind, source_id, source_revision, status, private_error "
                        + "FROM personal_group_reconciliation_items WHERE user_id=? AND (" + sourcePredicate(keys)
                        + ") ORDER BY source_kind, source_id, source_revision, item_kind, id",
                rs -> {
                    result.computeIfAbsent(new SourceKey(rs.getString("source_kind"), rs.getLong("source_id")),
                            ignored -> new ArrayList<>()).add(new PendingItem(rs.getString("item_kind"),
                            rs.getLong("source_id"), rs.getLong("source_revision"), rs.getString("status"),
                            rs.getString("private_error")));
                }, sourceArguments(userId, keys));
        return result;
    }

    private boolean alreadyAccepted(Long userId, String sourceKind, Long sourceId, String component, Long componentId) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM personal_group_projection_postings
                WHERE user_id=? AND source_kind=? AND source_id=? AND component_kind=? AND component_id=?
                """, Integer.class, userId, sourceKind, sourceId, component, componentId);
        return count != null && count > 0;
    }

    private void requireUnacceptedCompensation(Long userId, Long receiptId, Long compensationId) {
        Integer accepted = jdbc.queryForObject("""
                SELECT COUNT(*) FROM personal_group_reconciliation_items
                WHERE user_id=? AND source_kind='COMPENSATION' AND source_id=?
                  AND item_kind='COMPENSATION' AND status='ACCEPTED'
                """, Integer.class, userId, compensationId);
        if ((accepted != null && accepted > 0)
                || alreadyAccepted(userId, "SETTLEMENT", receiptId, "COMPENSATION", compensationId))
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.PROJECTION_ALREADY_APPLIED,
                    "This compensation has already been reconciled");
    }

    private Long nullableLong(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private void requireUser(Long userId) {
        if (userId == null) throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.ACCESS_DENIED, "Access denied");
    }

    private ApiException bad(String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_PERSONAL_COMPONENT,
                "Invalid personal projection", Map.of(field, message));
    }

    private ApiException projectionStale(String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.PROJECTION_STALE, message);
    }

    private ApiException projectionSourceRequired(String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.PROJECTION_SOURCE_REQUIRED, message);
    }

    private ApiException expenseNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.GROUP_EXPENSE_NOT_FOUND, "Group expense not found");
    }

    private ApiException receiptNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.GROUP_SETTLEMENT_NOT_FOUND, "Settlement receipt not found");
    }

    private ApiException compensationNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.GROUP_SETTLEMENT_NOT_FOUND, "Settlement compensation not found");
    }

    private record Head(long id, long projectionRevision, long acceptedSourceRevision, String state) {}
    private record Snapshot(long headId, long projectionRevision, long sourceRevision, String mode,
            Long moneyAccountId, Long categoryId, BigDecimal expenseAmount, BigDecimal sourceAmount,
            LocalDate date, Map<Long, BigDecimal> movements, Map<String, Long> partyAccounts, Long transactionId) {}
    private record ExpenseTarget(String mode, Long moneyAccountId, Category expenseCategory,
            BigDecimal expenseAmount, Map<Long, BigDecimal> movements, Map<String, Long> partyAccounts) {
        static ExpenseTarget empty(String mode) {
            return new ExpenseTarget(mode, null, null, ZERO, Map.of(), Map.of());
        }
    }
    private record SettlementTarget(BigDecimal netAmount, Long moneyAccountId, Map<Long, BigDecimal> movements,
                                    Map<String, Long> partyAccounts, boolean ownerDebtor) {}
    private record ProjectionPayload(String schema, Long groupId, Long sourceId, ProjectionRequest request) {}
}
