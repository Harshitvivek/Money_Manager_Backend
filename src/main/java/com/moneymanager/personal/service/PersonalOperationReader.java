package com.moneymanager.personal.service;

import com.moneymanager.account.entity.AccountGroup;
import com.moneymanager.personal.dto.PersonalOperationResponses.DebtReference;
import com.moneymanager.personal.dto.PersonalOperationResponses.PersonalOperationResponse;
import com.moneymanager.personal.entity.DebtDirection;
import com.moneymanager.personal.entity.DebtPaymentDirection;
import com.moneymanager.personal.entity.PersonalDebtOrigin;
import com.moneymanager.personal.entity.PersonalDebtPayment;
import com.moneymanager.personal.entity.PersonalOperation;
import com.moneymanager.personal.entity.PersonalReportingComponent;
import com.moneymanager.personal.repository.PersonalDebtEventRepository;
import com.moneymanager.personal.repository.PersonalDebtOriginRepository;
import com.moneymanager.personal.repository.PersonalDebtPaymentRepository;
import com.moneymanager.personal.repository.PersonalOperationRepository;
import com.moneymanager.personal.repository.PersonalReportingComponentRepository;
import com.moneymanager.transaction.dto.TransactionResponses.FinancialComponent;
import com.moneymanager.transaction.entity.AccountEntry;
import com.moneymanager.transaction.entity.EntryKind;
import com.moneymanager.transaction.repository.AccountEntryRepository;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Builds owner-only classified views of personal operations from their append-only records. */
@Service
public class PersonalOperationReader {
    private final PersonalOperationRepository operations;
    private final PersonalReportingComponentRepository components;
    private final PersonalDebtOriginRepository origins;
    private final PersonalDebtEventRepository events;
    private final AccountEntryRepository entries;
    private final PersonalDebtPaymentRepository payments;

    public PersonalOperationReader(PersonalOperationRepository operations, PersonalReportingComponentRepository components,
                                   PersonalDebtOriginRepository origins, PersonalDebtEventRepository events,
                                   AccountEntryRepository entries, PersonalDebtPaymentRepository payments) {
        this.operations = operations;
        this.components = components;
        this.origins = origins;
        this.events = events;
        this.entries = entries;
        this.payments = payments;
    }

    public static String debtRef(Long originId) {
        return "origin:" + originId;
    }

    /** Owner-only classification of a server-managed transaction row (operation or debt payment). */
    public record Classification(Long operationId, BigDecimal ownExpenseAmount, List<FinancialComponent> components) {}

    /**
     * Returns classifications keyed by transaction ID for the given transactions that are personal operations or
     * direct-personal debt payments. A payment is never an expense, so its own expense amount is zero.
     */
    @Transactional(readOnly = true)
    public Map<Long, Classification> classify(Long userId, Collection<Long> operationTransactionIds,
                                              Collection<Long> paymentTransactionIds) {
        Map<Long, Classification> result = new HashMap<>();
        if (!operationTransactionIds.isEmpty()) {
            views(userId, operations.findByUserIdAndTransactionIdIn(userId, operationTransactionIds)).forEach(view ->
                    result.put(view.transactionId(), new Classification(view.operationId(), view.ownExpenseAmount(),
                            view.components())));
        }
        if (!paymentTransactionIds.isEmpty()) {
            for (PersonalDebtPayment payment : payments.findForTransactions(userId, paymentTransactionIds)) {
                BigDecimal money = payment.getDirection() == DebtPaymentDirection.RECEIVED
                        ? payment.getAmount() : payment.getAmount().negate();
                result.put(payment.getTransaction().getId(), new Classification(payment.getOrigin().getOperation().getId(),
                        BigDecimal.ZERO.setScale(2), List.of(
                        new FinancialComponent("MONEY", payment.getMoneyAccount().getId(), null, money, null, null),
                        new FinancialComponent("PERSON", payment.getOrigin().getPersonAccount().getId(), null,
                                money.negate(), null, debtRef(payment.getOrigin().getId())))));
            }
        }
        return result;
    }

    @Transactional(readOnly = true)
    public PersonalOperationResponse view(Long userId, PersonalOperation operation) {
        return views(userId, List.of(operation)).getFirst();
    }

    private List<PersonalOperationResponse> views(Long userId, List<PersonalOperation> found) {
        if (found.isEmpty()) return List.of();
        List<Long> operationIds = found.stream().map(PersonalOperation::getId).toList();
        List<Long> transactionIds = found.stream().map(operation -> operation.getTransaction().getId()).toList();
        Map<Long, List<AccountEntry>> entriesByTransaction = entries.findForTransactions(userId, transactionIds).stream()
                .collect(Collectors.groupingBy(entry -> entry.getTransaction().getId()));
        Map<Long, PersonalReportingComponent> expenseByOperation = new HashMap<>();
        components.currentForOperations(userId, operationIds)
                .forEach(component -> expenseByOperation.put(component.getOperation().getId(), component));
        Map<Long, List<PersonalDebtOrigin>> originsByOperation = new LinkedHashMap<>();
        List<PersonalDebtOrigin> allOrigins = origins.findForOperations(userId, operationIds);
        allOrigins.forEach(origin -> originsByOperation.computeIfAbsent(origin.getOperation().getId(), id -> new ArrayList<>()).add(origin));
        Map<Long, BigDecimal> outstanding = new HashMap<>();
        if (!allOrigins.isEmpty()) {
            events.signedOutstanding(userId, allOrigins.stream().map(PersonalDebtOrigin::getId).toList())
                    .forEach(row -> outstanding.put((Long) row[0], (BigDecimal) row[1]));
        }
        List<PersonalOperationResponse> result = new ArrayList<>();
        for (PersonalOperation operation : found) {
            List<PersonalDebtOrigin> operationOrigins = originsByOperation.getOrDefault(operation.getId(), List.of());
            Map<Long, Long> originByPerson = new HashMap<>();
            operationOrigins.forEach(origin -> originByPerson.put(origin.getPersonAccount().getId(), origin.getId()));
            EntryKind currentKind = operation.getRevision() == 0 ? EntryKind.POST : EntryKind.CORRECTION_POST;
            List<FinancialComponent> parts = new ArrayList<>();
            entriesByTransaction.getOrDefault(operation.getTransaction().getId(), List.of()).stream()
                    .filter(entry -> entry.getRevision() == operation.getRevision() && entry.getEntryKind() == currentKind)
                    .sorted(Comparator.comparing((AccountEntry entry) -> entry.getAccount().getAccountGroup() == AccountGroup.MONEY ? 0 : 1)
                            .thenComparing(entry -> entry.getAccount().getId()))
                    .forEach(entry -> {
                        Long accountId = entry.getAccount().getId();
                        boolean money = entry.getAccount().getAccountGroup() == AccountGroup.MONEY;
                        Long originId = originByPerson.get(accountId);
                        parts.add(new FinancialComponent(money ? "MONEY" : "PERSON", accountId, null,
                                entry.getSignedAmount(), null, money || originId == null ? null : debtRef(originId)));
                    });
            PersonalReportingComponent expense = expenseByOperation.get(operation.getId());
            if (expense != null) {
                parts.add(new FinancialComponent("EXPENSE", null, expense.getCategory().getId(), null,
                        expense.getAmount(), null));
            }
            List<DebtReference> debts = operationOrigins.stream().map(origin -> {
                BigDecimal signed = outstanding.getOrDefault(origin.getId(), BigDecimal.ZERO.setScale(2));
                DebtDirection direction = signed.signum() > 0 ? DebtDirection.RECEIVABLE
                        : signed.signum() < 0 ? DebtDirection.PAYABLE : DebtDirection.SETTLED;
                return new DebtReference(debtRef(origin.getId()), origin.getPersonAccount().getId(),
                        origin.getOriginDirection(), direction, signed, origin.getPositionRevision());
            }).toList();
            result.add(new PersonalOperationResponse(operation.getId(), operation.getTransaction().getId(),
                    operation.getKind(), operation.getRevision(), operation.getStatus(), operation.getTransactionDate(),
                    operation.getPaidAmount(), operation.getOwnExpenseAmount(), operation.getTransaction().getDescription(),
                    List.copyOf(parts), debts, operation.getCreatedAt(), operation.getUpdatedAt()));
        }
        return result;
    }
}
