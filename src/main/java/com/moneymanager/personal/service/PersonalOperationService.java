package com.moneymanager.personal.service;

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
import com.moneymanager.personal.dto.PersonalOperationChangeRequest;
import com.moneymanager.personal.dto.PersonalOperationRequest;
import com.moneymanager.personal.dto.PersonalOperationResponses.DebtEffect;
import com.moneymanager.personal.dto.PersonalOperationResponses.MoneyEffect;
import com.moneymanager.personal.dto.PersonalOperationResponses.OperationPreview;
import com.moneymanager.personal.dto.PersonalOperationResponses.PersonalOperationResponse;
import com.moneymanager.personal.dto.PersonalOperationResponses.RevisionResponse;
import com.moneymanager.personal.entity.*;
import com.moneymanager.personal.repository.*;
import com.moneymanager.transaction.entity.*;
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
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Posts one personal payment-on-behalf operation atomically: one ON_BEHALF transaction, its aggregated account
 * entries, the owner's reportable expense component, signed debt origins/events, history and the idempotency record.
 * Lock order (a subsequence of the specification's global order): user, then private accounts by ascending ID, then
 * the private category.
 */
@Service
public class PersonalOperationService {
    public static final String CREATE_OPERATION = "PERSONAL_EXPENSE_OPERATION_CREATE";
    public static final String CORRECT_OPERATION = "PERSONAL_EXPENSE_OPERATION_CORRECT";
    public static final String REVERSE_OPERATION = "PERSONAL_EXPENSE_OPERATION_REVERSE";
    static final int MAX_SHARES = 50;
    private static final String PAYLOAD_SCHEMA = "personal-expense-operation.create.v1";
    private static final String CORRECT_SCHEMA = "personal-expense-operation.correct.v1";
    private static final String REVERSE_SCHEMA = "personal-expense-operation.reverse.v1";
    private static final BigDecimal MIN_POSITIVE = new BigDecimal("0.01");
    private final boolean enabled;
    private final UserRepository users;
    private final AccountRepository accounts;
    private final CategoryRepository categories;
    private final FinancialTransactionRepository transactions;
    private final AccountEntryRepository entries;
    private final PersonalOperationRepository operations;
    private final PersonalOperationRevisionRepository revisions;
    private final PersonalReportingComponentRepository components;
    private final PersonalDebtOriginRepository origins;
    private final PersonalDebtEventRepository events;
    private final TransactionDependencyRepository dependencies;
    private final TransactionCategoryHistoryRepository categoryHistory;
    private final LedgerBalanceService balances;
    private final FinancialIdempotencyStore idempotency;
    private final PersonalOperationReader reader;
    private final ObjectMapper mapper;

    public PersonalOperationService(@Value("${app.features.personal-operations:false}") boolean enabled,
                                    UserRepository users, AccountRepository accounts, CategoryRepository categories,
                                    FinancialTransactionRepository transactions, AccountEntryRepository entries,
                                    PersonalOperationRepository operations, PersonalOperationRevisionRepository revisions,
                                    PersonalReportingComponentRepository components, PersonalDebtOriginRepository origins,
                                    PersonalDebtEventRepository events, TransactionDependencyRepository dependencies,
                                    TransactionCategoryHistoryRepository categoryHistory, LedgerBalanceService balances,
                                    FinancialIdempotencyStore idempotency, PersonalOperationReader reader, ObjectMapper mapper) {
        this.enabled = enabled;
        this.users = users;
        this.accounts = accounts;
        this.categories = categories;
        this.transactions = transactions;
        this.entries = entries;
        this.operations = operations;
        this.revisions = revisions;
        this.components = components;
        this.origins = origins;
        this.events = events;
        this.dependencies = dependencies;
        this.categoryHistory = categoryHistory;
        this.balances = balances;
        this.idempotency = idempotency;
        this.reader = reader;
        this.mapper = mapper;
    }

    public boolean enabled() {
        return enabled;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public StoredResponse create(Long userId, String idempotencyKey, PersonalOperationRequest request) {
        FinancialIdempotencyStore.validateKey(idempotencyKey);
        CreatePayload payload = validate(request);
        String fingerprint = idempotency.fingerprint(payload);
        User user = users.findByIdForUpdate(userId).orElseThrow(() ->
                new ApiException(HttpStatus.FORBIDDEN, ErrorCode.TRANSACTION_ACCESS_DENIED, "Access denied"));
        Optional<StoredResponse> replay = idempotency.replay(userId, idempotencyKey, CREATE_OPERATION, fingerprint);
        if (replay.isPresent()) return replay.get();
        if (!enabled)
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.FEATURE_DISABLED, "Payments on behalf are not enabled");

        Map<Long, BigDecimal> movements = movements(payload);
        Map<Long, Account> locked = new LinkedHashMap<>();
        for (Long accountId : movements.keySet()) {
            locked.put(accountId, accounts.findLockedByIdAndUserId(accountId, userId).orElseThrow(() ->
                    new ApiException(HttpStatus.NOT_FOUND, ErrorCode.ACCOUNT_NOT_FOUND, "Account not found")));
        }
        validateAccounts(payload, locked);
        Category category = payload.expenseCategoryId() == null ? null : lockExpenseCategory(userId, payload.expenseCategoryId());
        for (Map.Entry<Long, BigDecimal> movement : movements.entrySet()) {
            Account account = locked.get(movement.getKey());
            if (account.getAccountGroup() == AccountGroup.MONEY && movement.getValue().signum() < 0
                    && balances.balance(userId, account).add(movement.getValue()).signum() < 0)
                throw new ApiException(HttpStatus.CONFLICT, ErrorCode.INSUFFICIENT_BALANCE, "Insufficient account balance");
        }

        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        FinancialTransaction transaction = new FinancialTransaction();
        transaction.setUser(user);
        transaction.setType(TransactionType.ON_BEHALF);
        transaction.setAmount(payload.paidAmount());
        transaction.setTransactionDate(payload.transactionDate());
        transaction.setSourceAccount(payload.moneyAccountId() == null ? null : locked.get(payload.moneyAccountId()));
        List<Long> persons = personAccountIds(payload);
        transaction.setPersonAccount(persons.size() == 1 ? locked.get(persons.getFirst()) : null);
        transaction.setCategory(category);
        transaction.setDescription(payload.description());
        transaction.setStatus(TransactionStatus.POSTED);
        transaction.setIdempotencyKey(idempotencyKey);
        transaction.setRevision(0);
        transaction.setCreatedAt(now);
        transaction.setUpdatedAt(now);
        transactions.saveAndFlush(transaction);

        for (Map.Entry<Long, BigDecimal> movement : movements.entrySet()) {
            AccountEntry entry = new AccountEntry();
            entry.setUser(user);
            entry.setTransaction(transaction);
            entry.setAccount(locked.get(movement.getKey()));
            entry.setSignedAmount(movement.getValue());
            entry.setRevision(0);
            entry.setEntryKind(EntryKind.POST);
            entry.setEffectiveDate(payload.transactionDate());
            entry.setCreatedAt(now);
            entries.saveAndFlush(entry);
        }

        PersonalOperation operation = new PersonalOperation();
        operation.setUser(user);
        operation.setTransaction(transaction);
        operation.setKind(payload.kind());
        operation.setStatus(TransactionStatus.POSTED);
        operation.setRevision(0);
        operation.setTransactionDate(payload.transactionDate());
        operation.setPaidAmount(payload.paidAmount());
        operation.setOwnExpenseAmount(payload.ownExpenseAmount());
        operation.setCreatedAt(now);
        operation.setUpdatedAt(now);
        operations.saveAndFlush(operation);

        if (payload.ownExpenseAmount().signum() > 0) {
            PersonalReportingComponent expense = new PersonalReportingComponent();
            expense.setUser(user);
            expense.setOperation(operation);
            expense.setTransaction(transaction);
            expense.setRevision(0);
            expense.setCategory(category);
            expense.setAmount(payload.ownExpenseAmount());
            expense.setExpenseDate(payload.transactionDate());
            expense.setCreatedAt(now);
            components.saveAndFlush(expense);
            categoryHistory.record(userId, transaction.getId(), category.getId(), now);
        }

        for (Long personId : persons) {
            BigDecimal signed = movements.get(personId);
            PersonalDebtOrigin origin = new PersonalDebtOrigin();
            origin.setUser(user);
            origin.setOperation(operation);
            origin.setPersonAccount(locked.get(personId));
            origin.setOriginDirection(signed.signum() > 0 ? DebtDirection.RECEIVABLE : DebtDirection.PAYABLE);
            origin.setPositionRevision(0);
            origin.setCreatedAt(now);
            origin.setUpdatedAt(now);
            origins.saveAndFlush(origin);
            PersonalDebtEvent event = new PersonalDebtEvent();
            event.setUser(user);
            event.setOrigin(origin);
            event.setOperation(operation);
            event.setOperationRevision(0);
            event.setTransaction(transaction);
            event.setEventKind(DebtEventKind.ORIGIN);
            event.setSignedAmount(signed);
            event.setPositionRevision(0);
            event.setEffectiveDate(payload.transactionDate());
            event.setCreatedAt(now);
            events.saveAndFlush(event);
        }

        dependencies.record(userId, transaction.getId(), "PERSONAL_OPERATION", operation.getId().toString(), now);
        PersonalOperationResponse result = reader.view(userId, operation);
        PersonalOperationRevision revision = new PersonalOperationRevision();
        revision.setUser(user);
        revision.setOperation(operation);
        revision.setRevision(0);
        revision.setChangeKind("CREATE");
        revision.setAfterSnapshot(mapper.writeValueAsString(result));
        revision.setActor(user);
        revision.setCreatedAt(now);
        revisions.saveAndFlush(revision);
        return idempotency.record(user, idempotencyKey, CREATE_OPERATION, fingerprint, HttpStatus.CREATED.value(),
                ApiResponse.success(result), now);
    }

    /**
     * Corrects a posted operation by appending CORRECTION_REVERSAL/CORRECTION_POST entries at the next revision, a new
     * reporting component and one CORRECTION_ADJUSTMENT per changed debt basis. Payments are never rewritten, so an
     * already-settled debt may become a credit. Lock order: user, financial transaction, operation, origins (ascending
     * ID), accounts (ascending ID), category.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public StoredResponse correct(Long userId, String idempotencyKey, Long operationId, PersonalOperationChangeRequest request) {
        FinancialIdempotencyStore.validateKey(idempotencyKey);
        Map<String, String> errors = changeErrors(request);
        if (request.getReplacement() == null) errors.put("replacement", "Replacement operation is required");
        if (!errors.isEmpty())
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, "Request validation failed", errors);
        CreatePayload replacement = validate(request.getReplacement());
        CorrectPayload payload = new CorrectPayload(CORRECT_SCHEMA, operationId, request.getExpectedRevision(),
                request.getReason().strip(), replacement);
        String fingerprint = idempotency.fingerprint(payload);
        User user = lockUser(userId);
        Optional<StoredResponse> replay = idempotency.replay(userId, idempotencyKey, CORRECT_OPERATION, fingerprint);
        if (replay.isPresent()) return replay.get();
        if (!enabled)
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.FEATURE_DISABLED, "Payments on behalf are not enabled");

        PersonalOperation operation = lockPosted(userId, operationId, payload.expectedRevision());
        if (replacement.kind() != operation.getKind())
            throw component("replacement.kind", "The operation kind cannot change; reverse it and create a new operation");
        FinancialTransaction transaction = operation.getTransaction();
        List<PersonalDebtOrigin> existing = origins.findLockedForOperation(userId, operationId);
        Map<Long, BigDecimal> previous = currentMovements(userId, transaction);
        Map<Long, BigDecimal> next = movements(replacement);
        Set<Long> touched = new java.util.TreeSet<>(previous.keySet());
        touched.addAll(next.keySet());
        Map<Long, Account> locked = new LinkedHashMap<>();
        for (Long accountId : touched) {
            locked.put(accountId, accounts.findLockedByIdAndUserId(accountId, userId).orElseThrow(() ->
                    new ApiException(HttpStatus.NOT_FOUND, ErrorCode.ACCOUNT_NOT_FOUND, "Account not found")));
        }
        validateAccounts(replacement, locked);
        Category category = replacement.expenseCategoryId() == null ? null : lockExpenseCategory(userId, replacement.expenseCategoryId());
        for (Long accountId : touched) {
            Account account = locked.get(accountId);
            BigDecimal delta = next.getOrDefault(accountId, BigDecimal.ZERO).subtract(previous.getOrDefault(accountId, BigDecimal.ZERO));
            if (account.getAccountGroup() == AccountGroup.MONEY && delta.signum() < 0
                    && balances.balance(userId, account).add(delta).signum() < 0)
                throw new ApiException(HttpStatus.CONFLICT, ErrorCode.INSUFFICIENT_BALANCE, "Insufficient account balance");
        }

        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        String before = mapper.writeValueAsString(reader.view(userId, operation));
        int revision = operation.getRevision() + 1;
        appendEntries(user, transaction, locked, negate(previous), EntryKind.CORRECTION_REVERSAL, revision,
                operation.getTransactionDate(), now);
        appendEntries(user, transaction, locked, next, EntryKind.CORRECTION_POST, revision, replacement.transactionDate(), now);

        if (replacement.ownExpenseAmount().signum() > 0) {
            PersonalReportingComponent expense = new PersonalReportingComponent();
            expense.setUser(user);
            expense.setOperation(operation);
            expense.setTransaction(transaction);
            expense.setRevision(revision);
            expense.setCategory(category);
            expense.setAmount(replacement.ownExpenseAmount());
            expense.setExpenseDate(replacement.transactionDate());
            expense.setCreatedAt(now);
            components.saveAndFlush(expense);
            categoryHistory.record(userId, transaction.getId(), category.getId(), now);
        }

        Map<Long, PersonalDebtOrigin> byPerson = new TreeMap<>();
        existing.forEach(origin -> byPerson.put(origin.getPersonAccount().getId(), origin));
        List<Long> persons = personAccountIds(replacement);
        Set<Long> people = new java.util.TreeSet<>(byPerson.keySet());
        people.addAll(persons);
        for (Long personId : people) {
            BigDecimal target = persons.contains(personId) ? next.get(personId) : BigDecimal.ZERO.setScale(2);
            PersonalDebtOrigin origin = byPerson.get(personId);
            if (origin == null) {
                origin = new PersonalDebtOrigin();
                origin.setUser(user);
                origin.setOperation(operation);
                origin.setPersonAccount(locked.get(personId));
                origin.setOriginDirection(target.signum() > 0 ? DebtDirection.RECEIVABLE : DebtDirection.PAYABLE);
                origin.setPositionRevision(0);
                origin.setCreatedAt(now);
                origin.setUpdatedAt(now);
                origins.saveAndFlush(origin);
                appendDebtEvent(user, origin, operation, revision, DebtEventKind.CORRECTION_ADJUSTMENT, target, 0,
                        replacement.transactionDate(), now);
                continue;
            }
            BigDecimal delta = target.subtract(events.basis(userId, origin.getId()));
            if (delta.signum() == 0) continue;
            int position = origin.getPositionRevision() + 1;
            appendDebtEvent(user, origin, operation, revision, DebtEventKind.CORRECTION_ADJUSTMENT, delta, position,
                    replacement.transactionDate(), now);
            origin.setPositionRevision(position);
            origin.setUpdatedAt(now);
            origins.saveAndFlush(origin);
        }

        operation.setRevision(revision);
        operation.setTransactionDate(replacement.transactionDate());
        operation.setPaidAmount(replacement.paidAmount());
        operation.setOwnExpenseAmount(replacement.ownExpenseAmount());
        operation.setUpdatedAt(now);
        operations.saveAndFlush(operation);
        transaction.setAmount(replacement.paidAmount());
        transaction.setTransactionDate(replacement.transactionDate());
        transaction.setSourceAccount(replacement.moneyAccountId() == null ? null : locked.get(replacement.moneyAccountId()));
        transaction.setPersonAccount(persons.size() == 1 ? locked.get(persons.getFirst()) : null);
        transaction.setCategory(category);
        transaction.setDescription(replacement.description());
        transaction.setRevision(revision);
        transaction.setUpdatedAt(now);
        transactions.saveAndFlush(transaction);
        return recordChange(user, operation, revision, "CORRECTION", before, payload.reason(), idempotencyKey,
                CORRECT_OPERATION, fingerprint, now);
    }

    /**
     * Reverses a posted operation: REVERSAL entries of its current movements, REVERSAL_ADJUSTMENT of each debt basis
     * and no reporting component. Payments stay, so a paid debt becomes a credit to resolve with a debt payment.
     * Like the legacy reverse endpoint it is allowed while the feature flag is off and on archived accounts.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public StoredResponse reverse(Long userId, String idempotencyKey, Long operationId, PersonalOperationChangeRequest request) {
        FinancialIdempotencyStore.validateKey(idempotencyKey);
        Map<String, String> errors = changeErrors(request);
        if (request.getReplacement() != null) errors.put("replacement", "Field is not accepted");
        if (!errors.isEmpty())
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, "Request validation failed", errors);
        ReversePayload payload = new ReversePayload(REVERSE_SCHEMA, operationId, request.getExpectedRevision(),
                request.getReason().strip());
        String fingerprint = idempotency.fingerprint(payload);
        User user = lockUser(userId);
        Optional<StoredResponse> replay = idempotency.replay(userId, idempotencyKey, REVERSE_OPERATION, fingerprint);
        if (replay.isPresent()) return replay.get();

        PersonalOperation operation = lockPosted(userId, operationId, payload.expectedRevision());
        FinancialTransaction transaction = operation.getTransaction();
        List<PersonalDebtOrigin> existing = origins.findLockedForOperation(userId, operationId);
        Map<Long, BigDecimal> compensating = negate(currentMovements(userId, transaction));
        Map<Long, Account> locked = new LinkedHashMap<>();
        for (Long accountId : compensating.keySet()) {
            locked.put(accountId, accounts.findLockedByIdAndUserId(accountId, userId).orElseThrow(() ->
                    new ApiException(HttpStatus.NOT_FOUND, ErrorCode.ACCOUNT_NOT_FOUND, "Account not found")));
        }
        for (Map.Entry<Long, BigDecimal> movement : compensating.entrySet()) {
            Account account = locked.get(movement.getKey());
            if (account.getAccountGroup() == AccountGroup.MONEY && movement.getValue().signum() < 0
                    && balances.balance(userId, account).add(movement.getValue()).signum() < 0)
                throw new ApiException(HttpStatus.CONFLICT, ErrorCode.INSUFFICIENT_BALANCE, "Insufficient account balance");
        }

        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        String before = mapper.writeValueAsString(reader.view(userId, operation));
        int revision = operation.getRevision() + 1;
        appendEntries(user, transaction, locked, compensating, EntryKind.REVERSAL, revision, operation.getTransactionDate(), now);
        for (PersonalDebtOrigin origin : existing) {
            BigDecimal basis = events.basis(userId, origin.getId());
            if (basis.signum() == 0) continue;
            int position = origin.getPositionRevision() + 1;
            appendDebtEvent(user, origin, operation, revision, DebtEventKind.REVERSAL_ADJUSTMENT, basis.negate(), position,
                    operation.getTransactionDate(), now);
            origin.setPositionRevision(position);
            origin.setUpdatedAt(now);
            origins.saveAndFlush(origin);
        }
        operation.setRevision(revision);
        operation.setStatus(TransactionStatus.REVERSED);
        operation.setUpdatedAt(now);
        operations.saveAndFlush(operation);
        transaction.setRevision(revision);
        transaction.setStatus(TransactionStatus.REVERSED);
        transaction.setUpdatedAt(now);
        transactions.saveAndFlush(transaction);
        return recordChange(user, operation, revision, "REVERSAL", before, payload.reason(), idempotencyKey,
                REVERSE_OPERATION, fingerprint, now);
    }

    /** Previews {@link #create} with the same validation and arithmetic, without locks, writes or an idempotency key. */
    @Transactional(readOnly = true)
    public OperationPreview previewCreate(Long userId, PersonalOperationRequest request) {
        CreatePayload payload = validate(request);
        requireUser(userId);
        if (!enabled)
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.FEATURE_DISABLED, "Payments on behalf are not enabled");
        Map<Long, BigDecimal> next = movements(payload);
        Map<Long, Account> found = readAccounts(userId, next.keySet());
        validateAccounts(payload, found);
        if (payload.expenseCategoryId() != null)
            checkExpenseCategory(categories.findByIdAndUserId(payload.expenseCategoryId(), userId));
        return preview("CREATE", userId, payload.kind(), null, payload.transactionDate(), payload.paidAmount(),
                payload.ownExpenseAmount(), payload.expenseCategoryId(), null, found, Map.of(), next, List.of(),
                personAccountIds(payload));
    }

    /** Previews {@link #correct}: same checks except the reason, which is only required when posting. */
    @Transactional(readOnly = true)
    public OperationPreview previewCorrection(Long userId, Long operationId, PersonalOperationChangeRequest request) {
        Map<String, String> errors = previewErrors(request);
        if (request.getReplacement() == null) errors.put("replacement", "Replacement operation is required");
        if (!errors.isEmpty())
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, "Request validation failed", errors);
        CreatePayload replacement = validate(request.getReplacement());
        requireUser(userId);
        if (!enabled)
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.FEATURE_DISABLED, "Payments on behalf are not enabled");
        PersonalOperation operation = findPosted(userId, operationId, request.getExpectedRevision());
        if (replacement.kind() != operation.getKind())
            throw component("replacement.kind", "The operation kind cannot change; reverse it and create a new operation");
        Map<Long, BigDecimal> previous = currentMovements(userId, operation.getTransaction());
        Map<Long, BigDecimal> next = movements(replacement);
        Set<Long> touched = new java.util.TreeSet<>(previous.keySet());
        touched.addAll(next.keySet());
        Map<Long, Account> found = readAccounts(userId, touched);
        validateAccounts(replacement, found);
        if (replacement.expenseCategoryId() != null)
            checkExpenseCategory(categories.findByIdAndUserId(replacement.expenseCategoryId(), userId));
        return preview("CORRECTION", userId, operation.getKind(), operation.getRevision(), replacement.transactionDate(),
                replacement.paidAmount(), replacement.ownExpenseAmount(), replacement.expenseCategoryId(),
                operation.getOwnExpenseAmount(), found, previous, next,
                origins.findForOperations(userId, List.of(operationId)), personAccountIds(replacement));
    }

    /** Previews {@link #reverse}; like reversal it is available while the feature flag is off. */
    @Transactional(readOnly = true)
    public OperationPreview previewReversal(Long userId, Long operationId, PersonalOperationChangeRequest request) {
        Map<String, String> errors = previewErrors(request);
        if (request.getReplacement() != null) errors.put("replacement", "Field is not accepted");
        if (!errors.isEmpty())
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, "Request validation failed", errors);
        requireUser(userId);
        PersonalOperation operation = findPosted(userId, operationId, request.getExpectedRevision());
        Map<Long, BigDecimal> previous = currentMovements(userId, operation.getTransaction());
        PersonalReportingComponent current = components.currentForOperations(userId, List.of(operationId)).stream()
                .findFirst().orElse(null);
        return preview("REVERSAL", userId, operation.getKind(), operation.getRevision(), operation.getTransactionDate(),
                operation.getPaidAmount(), BigDecimal.ZERO.setScale(2), current == null ? null : current.getCategory().getId(),
                operation.getOwnExpenseAmount(), readAccounts(userId, previous.keySet()), previous, Map.of(),
                origins.findForOperations(userId, List.of(operationId)), List.of());
    }

    /**
     * Applies the posting rules shared with create/correct/reverse: money delta = next − previous movement, the
     * insufficient-funds rule on negative money deltas, and debt change = target basis − current basis.
     */
    private OperationPreview preview(String change, Long userId, PersonalOperationKind kind, Integer expectedRevision,
                                     LocalDate date, BigDecimal paid, BigDecimal own, Long categoryId, BigDecimal previousOwn,
                                     Map<Long, Account> found, Map<Long, BigDecimal> previous, Map<Long, BigDecimal> next,
                                     List<PersonalDebtOrigin> existing, List<Long> persons) {
        BigDecimal zero = BigDecimal.ZERO.setScale(2);
        List<MoneyEffect> money = new ArrayList<>();
        boolean sufficient = true;
        for (Account account : found.values()) {
            if (account.getAccountGroup() != AccountGroup.MONEY) continue;
            BigDecimal delta = next.getOrDefault(account.getId(), zero).subtract(previous.getOrDefault(account.getId(), zero));
            if (delta.signum() == 0) continue;
            BigDecimal before = balances.balance(userId, account).setScale(2);
            BigDecimal after = before.add(delta);
            boolean ok = delta.signum() >= 0 || after.signum() >= 0;
            sufficient &= ok;
            money.add(new MoneyEffect(account.getId(), delta.setScale(2), before, after.setScale(2), ok));
        }
        Map<Long, PersonalDebtOrigin> byPerson = new TreeMap<>();
        existing.forEach(origin -> byPerson.put(origin.getPersonAccount().getId(), origin));
        Set<Long> people = new java.util.TreeSet<>(byPerson.keySet());
        people.addAll(persons);
        List<DebtEffect> debts = new ArrayList<>();
        for (Long personId : people) {
            BigDecimal target = persons.contains(personId) ? next.get(personId) : zero;
            PersonalDebtOrigin origin = byPerson.get(personId);
            BigDecimal basis = origin == null ? zero : events.basis(userId, origin.getId());
            BigDecimal before = origin == null ? zero : events.outstanding(userId, origin.getId());
            BigDecimal delta = target.subtract(basis).setScale(2);
            BigDecimal after = before.add(delta).setScale(2);
            debts.add(new DebtEffect(origin == null ? null : PersonalOperationReader.debtRef(origin.getId()), personId,
                    delta, before.setScale(2), after, after.signum() > 0 ? DebtDirection.RECEIVABLE
                    : after.signum() < 0 ? DebtDirection.PAYABLE : DebtDirection.SETTLED));
        }
        return new OperationPreview(change, kind, expectedRevision, date, paid, own.setScale(2), categoryId,
                previousOwn == null ? null : previousOwn.setScale(2), List.copyOf(money), List.copyOf(debts), sufficient);
    }

    private void requireUser(Long userId) {
        if (!users.existsById(userId))
            throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.TRANSACTION_ACCESS_DENIED, "Access denied");
    }

    /** Non-locking reads in ascending ID order, failing exactly like the locked reads of the posting methods. */
    private Map<Long, Account> readAccounts(Long userId, Set<Long> accountIds) {
        Map<Long, Account> found = new LinkedHashMap<>();
        for (Long accountId : new java.util.TreeSet<>(accountIds)) {
            found.put(accountId, accounts.findByIdAndUserId(accountId, userId).orElseThrow(() ->
                    new ApiException(HttpStatus.NOT_FOUND, ErrorCode.ACCOUNT_NOT_FOUND, "Account not found")));
        }
        return found;
    }

    private PersonalOperation findPosted(Long userId, Long operationId, int expectedRevision) {
        PersonalOperation operation = find(userId, operationId);
        if (operation.getStatus() != TransactionStatus.POSTED)
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.TRANSACTION_ALREADY_REVERSED, "Operation is already reversed");
        if (operation.getRevision() != expectedRevision)
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.REVISION_CONFLICT, "The operation changed; reload and retry",
                    Map.of("expectedRevision", "Current revision is " + operation.getRevision()));
        return operation;
    }

    /** Preview requests need an expected revision; a supplied reason is checked like the posting request. */
    private static Map<String, String> previewErrors(PersonalOperationChangeRequest request) {
        Map<String, String> errors = new LinkedHashMap<>(request.rejectedFields());
        if (request.getExpectedRevision() == null || request.getExpectedRevision() < 0)
            errors.put("expectedRevision", "Expected revision is required");
        if (request.getReason() != null && request.getReason().strip().length() > 500)
            errors.put("reason", "Reason must be at most 500 characters");
        return errors;
    }

    private User lockUser(Long userId) {
        return users.findByIdForUpdate(userId).orElseThrow(() ->
                new ApiException(HttpStatus.FORBIDDEN, ErrorCode.TRANSACTION_ACCESS_DENIED, "Access denied"));
    }

    /** Locks the financial transaction, then the operation, and checks status and expected revision. */
    private PersonalOperation lockPosted(Long userId, Long operationId, int expectedRevision) {
        PersonalOperation found = find(userId, operationId);
        transactions.findLockedByIdAndUserId(found.getTransaction().getId(), userId).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, ErrorCode.PERSONAL_OPERATION_NOT_FOUND, "Personal operation not found"));
        PersonalOperation operation = operations.findLockedByIdAndUserId(operationId, userId).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, ErrorCode.PERSONAL_OPERATION_NOT_FOUND, "Personal operation not found"));
        if (operation.getStatus() != TransactionStatus.POSTED)
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.TRANSACTION_ALREADY_REVERSED, "Operation is already reversed");
        if (operation.getRevision() != expectedRevision)
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.REVISION_CONFLICT, "The operation changed; reload and retry",
                    Map.of("expectedRevision", "Current revision is " + operation.getRevision()));
        return operation;
    }

    /** Current signed movement per account (sorted by account ID): the entries of the operation's current revision. */
    private Map<Long, BigDecimal> currentMovements(Long userId, FinancialTransaction transaction) {
        EntryKind kind = transaction.getRevision() == 0 ? EntryKind.POST : EntryKind.CORRECTION_POST;
        Map<Long, BigDecimal> movements = new TreeMap<>();
        entries.findByUserIdAndTransactionIdAndRevisionAndEntryKind(userId, transaction.getId(), transaction.getRevision(), kind)
                .forEach(entry -> movements.merge(entry.getAccount().getId(), entry.getSignedAmount(), BigDecimal::add));
        return movements;
    }

    private static Map<Long, BigDecimal> negate(Map<Long, BigDecimal> movements) {
        Map<Long, BigDecimal> negated = new TreeMap<>();
        movements.forEach((accountId, amount) -> negated.put(accountId, amount.negate()));
        return negated;
    }

    private void appendEntries(User user, FinancialTransaction transaction, Map<Long, Account> locked,
                               Map<Long, BigDecimal> movements, EntryKind kind, int revision, LocalDate effectiveDate,
                               Instant now) {
        for (Map.Entry<Long, BigDecimal> movement : movements.entrySet()) {
            if (movement.getValue().signum() == 0) continue;
            AccountEntry entry = new AccountEntry();
            entry.setUser(user);
            entry.setTransaction(transaction);
            entry.setAccount(locked.get(movement.getKey()));
            entry.setSignedAmount(movement.getValue());
            entry.setRevision(revision);
            entry.setEntryKind(kind);
            entry.setEffectiveDate(effectiveDate);
            entry.setCreatedAt(now);
            entries.saveAndFlush(entry);
        }
    }

    private void appendDebtEvent(User user, PersonalDebtOrigin origin, PersonalOperation operation, int operationRevision,
                                 DebtEventKind kind, BigDecimal signed, int position, LocalDate effectiveDate, Instant now) {
        PersonalDebtEvent event = new PersonalDebtEvent();
        event.setUser(user);
        event.setOrigin(origin);
        event.setOperation(operation);
        event.setOperationRevision(operationRevision);
        event.setTransaction(operation.getTransaction());
        event.setEventKind(kind);
        event.setSignedAmount(signed);
        event.setPositionRevision(position);
        event.setEffectiveDate(effectiveDate);
        event.setCreatedAt(now);
        events.saveAndFlush(event);
    }

    private StoredResponse recordChange(User user, PersonalOperation operation, int revision, String changeKind,
                                        String before, String reason, String idempotencyKey, String operationName,
                                        String fingerprint, Instant now) {
        PersonalOperationResponse result = reader.view(user.getId(), operation);
        PersonalOperationRevision history = new PersonalOperationRevision();
        history.setUser(user);
        history.setOperation(operation);
        history.setRevision(revision);
        history.setChangeKind(changeKind);
        history.setBeforeSnapshot(before);
        history.setAfterSnapshot(mapper.writeValueAsString(result));
        history.setReason(reason);
        history.setActor(user);
        history.setCreatedAt(now);
        revisions.saveAndFlush(history);
        return idempotency.record(user, idempotencyKey, operationName, fingerprint, HttpStatus.OK.value(),
                ApiResponse.success(result), now);
    }

    private static Map<String, String> changeErrors(PersonalOperationChangeRequest request) {
        Map<String, String> errors = new LinkedHashMap<>(request.rejectedFields());
        if (request.getExpectedRevision() == null || request.getExpectedRevision() < 0)
            errors.put("expectedRevision", "Expected revision is required");
        String reason = request.getReason() == null ? "" : request.getReason().strip();
        if (reason.isEmpty()) errors.put("reason", "Reason is required");
        else if (reason.length() > 500) errors.put("reason", "Reason must be at most 500 characters");
        return errors;
    }

    @Transactional(readOnly = true)
    public PersonalOperationResponse get(Long userId, Long operationId) {
        return reader.view(userId, find(userId, operationId));
    }

    @Transactional(readOnly = true)
    public List<RevisionResponse> revisions(Long userId, Long operationId) {
        find(userId, operationId);
        return revisions.findByUserIdAndOperationIdOrderByRevisionAsc(userId, operationId).stream()
                .map(revision -> new RevisionResponse(revision.getRevision(), revision.getChangeKind(), revision.getReason(),
                        revision.getBeforeSnapshot() == null ? null : mapper.readTree(revision.getBeforeSnapshot()),
                        mapper.readTree(revision.getAfterSnapshot()), revision.getCreatedAt()))
                .toList();
    }

    private PersonalOperation find(Long userId, Long operationId) {
        return operations.findByIdAndUserId(operationId, userId).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, ErrorCode.PERSONAL_OPERATION_NOT_FOUND, "Personal operation not found"));
    }

    /** Ledger movements per account, sorted by account ID (the lock order). */
    private Map<Long, BigDecimal> movements(CreatePayload payload) {
        Map<Long, BigDecimal> movements = new TreeMap<>();
        if (payload.kind() == PersonalOperationKind.OTHER_PAID_FOR_ME) {
            movements.put(payload.payerPersonAccountId(), payload.paidAmount().negate());
        } else {
            movements.put(payload.moneyAccountId(), payload.paidAmount().negate());
            payload.shares().forEach(share -> movements.put(share.personAccountId(), share.amount()));
        }
        return movements;
    }

    private List<Long> personAccountIds(CreatePayload payload) {
        return payload.kind() == PersonalOperationKind.OTHER_PAID_FOR_ME ? List.of(payload.payerPersonAccountId())
                : payload.shares().stream().map(SharePayload::personAccountId).toList();
    }

    private void validateAccounts(CreatePayload payload, Map<Long, Account> locked) {
        for (Account account : locked.values()) {
            if (account.getStatus() != AccountStatus.ACTIVE)
                throw new ApiException(HttpStatus.CONFLICT, ErrorCode.ACCOUNT_ARCHIVED, "Account is archived");
        }
        if (payload.moneyAccountId() != null && locked.get(payload.moneyAccountId()).getAccountGroup() != AccountGroup.MONEY)
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.MONEY_ACCOUNT_REQUIRED, "A money account is required",
                    Map.of("moneyAccountId", "Must be an active money account"));
        for (Long personId : personAccountIds(payload)) {
            if (locked.get(personId).getAccountGroup() != AccountGroup.PERSON) {
                String field = payload.kind() == PersonalOperationKind.OTHER_PAID_FOR_ME ? "payerPersonAccountId" : "shares";
                throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.PERSON_ACCOUNT_REQUIRED, "A person account is required",
                        Map.of(field, "Must be an active person account"));
            }
        }
    }

    private Category lockExpenseCategory(Long userId, Long categoryId) {
        return checkExpenseCategory(categories.findLockedByIdAndUserId(categoryId, userId));
    }

    private static Category checkExpenseCategory(Optional<Category> found) {
        Category category = found.orElseThrow(() ->
                new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_CATEGORY, "Invalid category"));
        if (category.getStatus() != CategoryStatus.ACTIVE)
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_CATEGORY, "Category is inactive");
        if (category.getType() != CategoryType.EXPENSE)
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.CATEGORY_TYPE_MISMATCH, "An expense category is required");
        return category;
    }

    private CreatePayload validate(PersonalOperationRequest request) {
        Map<String, String> unknown = new LinkedHashMap<>(request.rejectedFields());
        if (request.getShares() != null) {
            for (int index = 0; index < request.getShares().size(); index++) {
                PersonalOperationRequest.Share share = request.getShares().get(index);
                if (share == null) continue;
                for (String field : share.rejectedFields().keySet()) unknown.put("shares[" + index + "]." + field, "Field is not accepted");
            }
        }
        if (request.getTransactionDate() == null) unknown.put("transactionDate", "Transaction date is required");
        String description = request.getDescription() == null ? null : request.getDescription().strip();
        if (description != null && description.isEmpty()) description = null;
        if (description != null && description.length() > 500) unknown.put("description", "Description must be at most 500 characters");
        if (!unknown.isEmpty())
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, "Request validation failed", unknown);

        PersonalOperationKind kind;
        try {
            kind = PersonalOperationKind.valueOf(request.getKind());
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw component("kind", "Kind must be OTHER_PAID_FOR_ME or I_PAID_FOR_OTHERS");
        }
        if (kind == PersonalOperationKind.OTHER_PAID_FOR_ME) {
            for (String field : List.of("paidAmount", "ownExpenseAmount")) {
                if (request.hasAmountField(field)) throw component(field, "Field is not allowed for this kind");
            }
            if (request.getMoneyAccountId() != null) throw component("moneyAccountId", "Field is not allowed for this kind");
            if (request.getShares() != null) throw component("shares", "Field is not allowed for this kind");
            if (request.getPayerPersonAccountId() == null) throw component("payerPersonAccountId", "Payer person account is required");
            if (request.getExpenseCategoryId() == null) throw component("expenseCategoryId", "Expense category is required");
            BigDecimal amount = amount("attributableAmount", request.getAttributableAmount(), false);
            return new CreatePayload(PAYLOAD_SCHEMA, kind, amount, amount, null, request.getPayerPersonAccountId(),
                    request.getExpenseCategoryId(), null, request.getTransactionDate(), description);
        }
        if (request.hasAmountField("attributableAmount")) throw component("attributableAmount", "Field is not allowed for this kind");
        if (request.getPayerPersonAccountId() != null) throw component("payerPersonAccountId", "Field is not allowed for this kind");
        if (request.getMoneyAccountId() == null) throw component("moneyAccountId", "Money account is required");
        BigDecimal paid = amount("paidAmount", request.getPaidAmount(), false);
        BigDecimal own = amount("ownExpenseAmount", request.getOwnExpenseAmount(), true);
        if (own.signum() > 0 && request.getExpenseCategoryId() == null)
            throw component("expenseCategoryId", "Expense category is required when your own share is positive");
        if (own.signum() == 0 && request.getExpenseCategoryId() != null)
            throw component("expenseCategoryId", "Expense category is not allowed when your own share is zero");
        List<PersonalOperationRequest.Share> requested = request.getShares();
        if (requested == null || requested.isEmpty())
            throw split("shares", "At least one share for another person is required");
        if (requested.size() > MAX_SHARES) throw split("shares", "At most " + MAX_SHARES + " shares are allowed");
        List<SharePayload> shares = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        BigDecimal total = own;
        for (int index = 0; index < requested.size(); index++) {
            PersonalOperationRequest.Share share = requested.get(index);
            String field = "shares[" + index + "]";
            if (share == null || share.getPersonAccountId() == null)
                throw component(field + ".personAccountId", "Person account is required");
            if (!seen.add(share.getPersonAccountId()))
                throw split(field + ".personAccountId", "Each person account may appear only once");
            if (share.getPersonAccountId().equals(request.getMoneyAccountId()))
                throw split(field + ".personAccountId", "A share cannot use the money account");
            BigDecimal amount = amount(field + ".amount", share.getAmount(), false);
            shares.add(new SharePayload(share.getPersonAccountId(), amount));
            total = total.add(amount);
        }
        if (total.compareTo(paid) != 0)
            throw split("shares", "Own expense plus all shares must equal the paid amount exactly");
        shares.sort(Comparator.comparing(SharePayload::personAccountId));
        return new CreatePayload(PAYLOAD_SCHEMA, kind, paid, own, request.getMoneyAccountId(), null,
                request.getExpenseCategoryId(), List.copyOf(shares), request.getTransactionDate(), description);
    }

    /** Exact amount: no rounding, at most 17 integer and 2 fractional digits. */
    static BigDecimal amount(String field, BigDecimal value, boolean allowZero) {
        if (value == null) throw invalidAmount(field, "Amount is required and must be a JSON number");
        BigDecimal stripped = value.stripTrailingZeros();
        int fraction = Math.max(stripped.scale(), 0);
        int integer = stripped.precision() - stripped.scale();
        if (fraction > 2 || integer > 17) throw invalidAmount(field, "Amount must have at most 17 integer and 2 decimal digits");
        if (value.signum() < 0 || (!allowZero && value.compareTo(MIN_POSITIVE) < 0))
            throw invalidAmount(field, allowZero ? "Amount cannot be negative" : "Amount must be at least 0.01");
        return value.setScale(2, RoundingMode.UNNECESSARY);
    }

    private static ApiException invalidAmount(String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_AMOUNT, "Invalid amount", Map.of(field, message));
    }

    private ApiException split(String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_SPLIT, "Invalid split", Map.of(field, message));
    }

    private ApiException component(String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_PERSONAL_COMPONENT, "Invalid personal operation",
                Map.of(field, message));
    }

    /** Versioned canonical payload used only for the idempotency fingerprint; never change v1 semantics. */
    record CreatePayload(String schema, PersonalOperationKind kind, BigDecimal paidAmount, BigDecimal ownExpenseAmount,
                         Long moneyAccountId, Long payerPersonAccountId, Long expenseCategoryId,
                         List<SharePayload> shares, LocalDate transactionDate, String description) {}

    record SharePayload(Long personAccountId, BigDecimal amount) {}

    record CorrectPayload(String schema, Long operationId, int expectedRevision, String reason, CreatePayload replacement) {}

    record ReversePayload(String schema, Long operationId, int expectedRevision, String reason) {}
}
