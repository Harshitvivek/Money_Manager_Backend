package com.moneymanager.group.service;

import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.group.dto.GroupDtos.PersonRef;
import com.moneymanager.group.dto.GroupReportDtos.Category;
import com.moneymanager.group.dto.GroupReportDtos.CategoryReport;
import com.moneymanager.group.dto.GroupReportDtos.BusinessSummary;
import com.moneymanager.group.dto.GroupReportDtos.DashboardActivity;
import com.moneymanager.group.dto.GroupReportDtos.DashboardActivityPage;
import com.moneymanager.group.dto.GroupReportDtos.MemberTotals;
import com.moneymanager.group.dto.GroupReportDtos.Summary;
import com.moneymanager.group.dto.GroupDtos.PageResponse;
import com.moneymanager.group.entity.ExpenseGroup;
import com.moneymanager.group.entity.GroupExpense;
import com.moneymanager.group.entity.GroupMembership;
import com.moneymanager.group.repository.ExpenseGroupRepository;
import com.moneymanager.group.repository.GroupExpenseAllocationRepository;
import com.moneymanager.group.repository.GroupExpenseRepository;
import com.moneymanager.group.repository.GroupExpenseRevisionRepository;
import com.moneymanager.group.repository.GroupMembershipRepository;
import com.moneymanager.group.repository.GroupSettlementCompensationRepository;
import com.moneymanager.group.repository.GroupSettlementReceiptRepository;
import com.moneymanager.group.service.GroupAccess.Access;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class GroupReportService {
    private static final String FULL = "FULL";
    private static final String PERSONAL_SLICE = "PERSONAL_SLICE";
    private static final BigDecimal ZERO = new BigDecimal("0.00");
    private static final String EXPENSE_DATE_BASIS = "Current effective expense revision transactionDate; reversed expenses contribute zero.";
    private static final String CORRECTION_DATE_BASIS = "Corrections replace the current effective revision and use its transactionDate; correction posting time is not a second expense.";
    private static final String SETTLEMENT_DATE_BASIS = "Confirmed receipts and compensations use their own transactionDate; pending proposals contribute zero.";

    private final boolean reportsEnabled;
    private final GroupAccess access;
    private final GroupViews views;
    private final GroupExpenseRepository expenses;
    private final GroupExpenseAllocationRepository allocations;
    private final GroupExpenseRevisionRepository revisions;
    private final GroupMembershipRepository memberships;
    private final ExpenseGroupRepository groups;
    private final GroupSettlementReceiptRepository receipts;
    private final GroupSettlementCompensationRepository compensations;

    public GroupReportService(@Value("${app.features.group-reports:false}") boolean reportsEnabled,
                              GroupAccess access, GroupViews views, GroupExpenseRepository expenses,
                              GroupExpenseAllocationRepository allocations, GroupExpenseRevisionRepository revisions,
                              GroupMembershipRepository memberships, ExpenseGroupRepository groups,
                              GroupSettlementReceiptRepository receipts,
                              GroupSettlementCompensationRepository compensations) {
        this.reportsEnabled = reportsEnabled;
        this.access = access;
        this.views = views;
        this.expenses = expenses;
        this.allocations = allocations;
        this.revisions = revisions;
        this.memberships = memberships;
        this.groups = groups;
        this.receipts = receipts;
        this.compensations = compensations;
    }

    public boolean enabled() {
        return reportsEnabled && access.enabled();
    }

    @Transactional(readOnly = true)
    public Summary summary(Long userId, Long groupId, LocalDate fromDate, LocalDate toDate, Long memberId,
                          Long categoryId, String status) {
        validate(fromDate, toDate, memberId, categoryId, status);
        Access caller = readableAccess(userId, groupId, memberId);
        GroupMembership me = caller.membership();
        boolean former = !me.isActive();
        Long viewer = former ? me.getId() : null;
        List<Object[]> aggregate = expenses.reportTotals(groupId, fromDate, toDate, categoryId, memberId, status, viewer);
        Object[] totals = aggregate.isEmpty() ? new Object[]{0L, ZERO, 0L} : aggregate.getFirst();
        BigDecimal totalExpense = decimal(totals[1]);
        long expenseCount = ((Number) totals[2]).longValue();
        Map<Long, BigDecimal> paid = sumById(expenses.reportPaidByMember(groupId, fromDate, toDate,
                categoryId, memberId, status, viewer));
        if (former) paid.keySet().removeIf(id -> !id.equals(me.getId()));
        Map<Long, BigDecimal> shares = sumById(allocations.reportShareByMember(groupId, fromDate, toDate,
                categoryId, memberId, status, viewer));
        Map<Long, BigDecimal> visibleMembers = new LinkedHashMap<>();
        paid.keySet().stream().sorted().forEach(id -> visibleMembers.put(id, BigDecimal.ZERO));
        shares.keySet().stream().sorted().forEach(id -> visibleMembers.putIfAbsent(id, BigDecimal.ZERO));
        List<GroupMembership> peopleRows = visibleMembers.isEmpty() ? List.of()
                : memberships.findAllById(visibleMembers.keySet());
        GroupViews.People peopleIndex = views.people(peopleRows.stream().map(GroupMembership::getUserId).toList());
        Map<Long, PersonRef> people = peopleRows.stream().collect(Collectors.toMap(GroupMembership::getId,
                member -> peopleIndex.of(member.getUserId())));
        List<MemberTotals> members = visibleMembers.keySet().stream().sorted()
                .map(id -> new MemberTotals(id, people.get(id), paid.getOrDefault(id, ZERO),
                        shares.getOrDefault(id, ZERO))).toList();
        BigDecimal totalPaid = paid.values().stream().reduce(ZERO, BigDecimal::add);
        BigDecimal totalShare = shares.values().stream().reduce(ZERO, BigDecimal::add);
        Long settlementMember = former ? me.getId() : memberId;
        BigDecimal settlementAmount = receipts.reportConfirmedAmount(groupId, fromDate, toDate, settlementMember);
        BigDecimal compensationAmount = compensations.reportConfirmedAmount(groupId, fromDate, toDate, settlementMember);
        BusinessSummary business = null;
        if (!former && GroupExpenseService.BUSINESS_EXPENSES.equals(caller.group().getGroupType())) {
            BigDecimal reimbursements = receipts.reportBusinessReimbursements(groupId, fromDate, toDate, memberId);
            BigDecimal businessCompensations = compensations.reportBusinessCompensations(groupId, fromDate, toDate,
                    memberId);
            business = new BusinessSummary(totalExpense, totalPaid, reimbursements, businessCompensations,
                    reimbursements.subtract(businessCompensations));
        }
        return new Summary(groupId, caller.group().getGroupType(), caller.group().getCurrency(),
                former ? PERSONAL_SLICE : FULL, fromDate, toDate, EXPENSE_DATE_BASIS, CORRECTION_DATE_BASIS,
                SETTLEMENT_DATE_BASIS, former ? null : totalExpense, former ? null : expenseCount, totalPaid,
                totalShare, settlementAmount, compensationAmount, business, members);
    }

    @Transactional(readOnly = true)
    public CategoryReport categories(Long userId, Long groupId, LocalDate fromDate, LocalDate toDate, Long memberId,
                                     Long categoryId, String status) {
        validate(fromDate, toDate, memberId, categoryId, status);
        Access caller = readableAccess(userId, groupId, memberId);
        GroupMembership me = caller.membership();
        boolean former = !me.isActive();
        List<Object[]> rows;
        if (former) {
            Map<CategoryKey, CategoryCount> mapped = new LinkedHashMap<>();
            mergeCategories(mapped, revisions.reportAuthoredCategories(groupId, me.getId(), fromDate, toDate,
                    categoryId, status));
            mergeCategories(mapped, revisions.reportPersonalShares(groupId, me.getId(), fromDate, toDate,
                    categoryId, status));
            rows = mapped.entrySet().stream().map(entry -> new Object[]{entry.getKey().id(), entry.getKey().name(),
                    entry.getValue().amount(), entry.getValue().count()}).toList();
        } else {
            rows = revisions.reportCategories(groupId, fromDate, toDate, categoryId, memberId, status);
        }
        List<Category> items = rows.stream().map(row -> new Category((Long) row[0], (String) row[1],
                        decimal(row[2]), ((Number) row[3]).longValue()))
                .sorted(Comparator.comparing(Category::totalExpense).reversed()
                        .thenComparing(item -> Objects.toString(item.categoryName(), ""), String.CASE_INSENSITIVE_ORDER))
                .toList();
        BigDecimal total = items.stream().map(Category::totalExpense).reduce(ZERO, BigDecimal::add);
        return new CategoryReport(groupId, caller.group().getCurrency(), former ? PERSONAL_SLICE : FULL,
                fromDate, toDate, former ? null : total, items);
    }

    @Transactional(readOnly = true)
    public DashboardActivityPage dashboardActivity(Long userId, Pageable pageable) {
        requireEnabled();
        Page<GroupExpense> page = expenses.dashboardRecent(userId,
                PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.unsorted()));
        List<Long> groupIds = page.getContent().stream().map(GroupExpense::getGroupId).distinct().toList();
        Map<Long, ExpenseGroup> groupById = groupIds.isEmpty() ? Map.of() : groups.findAllById(groupIds).stream()
                .collect(Collectors.toMap(ExpenseGroup::getId, group -> group));
        Map<Long, GroupMembership> membershipsByGroup = groupIds.isEmpty() ? Map.of()
                : memberships.findByUserIdAndGroupIds(userId, groupIds).stream()
                        .collect(Collectors.toMap(GroupMembership::getGroupId, membership -> membership));
        List<DashboardActivity> items = page.getContent().stream().map(expense -> {
            GroupMembership member = membershipsByGroup.get(expense.getGroupId());
            boolean full = member != null && (member.isActive() || expense.getAuthorMembershipId().equals(member.getId()));
            return new DashboardActivity(expense.getId(), expense.getGroupId(),
                    groupById.get(expense.getGroupId()).getName(), groupById.get(expense.getGroupId()).getGroupType(),
                    full ? FULL : PERSONAL_SLICE, expense.getStatus(), expense.getTransactionDate(),
                    full ? expense.getAmount() : null, expense.getDescription(), expense.getUpdatedAt());
        }).toList();
        return new DashboardActivityPage(PageResponse.of(page, items));
    }

    private Access readableAccess(Long userId, Long groupId, Long memberId) {
        requireEnabled();
        Access caller = access.access(groupId, userId);
        if (memberId != null) {
            access.memberInGroup(groupId, memberId);
            if (!caller.membership().isActive() && !memberId.equals(caller.membership().getId()))
                throw GroupAccess.permissionDenied("Former members can view only their own report");
        }
        return caller;
    }

    private void validate(LocalDate from, LocalDate to, Long memberId, Long categoryId, String status) {
        requireEnabled();
        if (from == null || to == null || from.isAfter(to))
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_DATE_RANGE,
                    "fromDate must not be after toDate");
        if (memberId != null && memberId < 1 || categoryId != null && categoryId < 1)
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "Invalid report filter");
        if (status != null && !Set.of(GroupExpense.POSTED, GroupExpense.REVERSED).contains(status))
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "status must be POSTED or REVERSED");
    }

    private void requireEnabled() {
        if (!enabled()) throw new ApiException(HttpStatus.CONFLICT, ErrorCode.FEATURE_DISABLED,
                "Group reports are not enabled");
    }

    private static Map<Long, BigDecimal> sumById(List<Object[]> rows) {
        Map<Long, BigDecimal> result = new HashMap<>();
        rows.forEach(row -> result.put((Long) row[0], decimal(row[1])));
        return result;
    }

    private static BigDecimal decimal(Object value) {
        return value == null ? ZERO : (BigDecimal) value;
    }

    private static void mergeCategories(Map<CategoryKey, CategoryCount> result, List<Object[]> rows) {
        for (Object[] row : rows) {
            CategoryKey key = new CategoryKey((Long) row[0], (String) row[1]);
            CategoryCount old = result.get(key);
            result.put(key, old == null
                    ? new CategoryCount(decimal(row[2]), ((Number) row[3]).longValue())
                    : new CategoryCount(old.amount().add(decimal(row[2])),
                            old.count() + ((Number) row[3]).longValue()));
        }
    }

    private record CategoryKey(Long id, String name) {}
    private record CategoryCount(BigDecimal amount, long count) {}
}
