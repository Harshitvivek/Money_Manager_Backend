package com.moneymanager.transaction.service;

import com.moneymanager.account.entity.Account;
import com.moneymanager.account.entity.AccountGroup;
import com.moneymanager.account.entity.AccountStatus;
import com.moneymanager.account.repository.AccountRepository;
import com.moneymanager.account.service.LedgerBalanceService;
import com.moneymanager.category.entity.Category;
import com.moneymanager.category.entity.CategoryStatus;
import com.moneymanager.category.entity.CategoryType;
import com.moneymanager.category.repository.CategoryRepository;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.group.service.GroupProjectionTransactionReader;
import com.moneymanager.personal.service.PersonalOperationReader;
import com.moneymanager.personal.service.PersonalOperationReader.Classification;
import com.moneymanager.repayment.dto.RepaymentRequest;
import com.moneymanager.repayment.dto.RepaymentResponses.RepaymentResponse;
import com.moneymanager.repayment.entity.Repayment;
import com.moneymanager.repayment.repository.RepaymentRepository;
import com.moneymanager.repayment.service.OutstandingCalculator;
import com.moneymanager.transaction.dto.TransactionRequest;
import com.moneymanager.transaction.dto.TransactionResponses.TransactionPage;
import com.moneymanager.transaction.dto.TransactionResponses.TransactionResponse;
import com.moneymanager.transaction.dto.TransactionResponses.GroupSource;
import com.moneymanager.transaction.entity.*;
import com.moneymanager.transaction.repository.*;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
public class TransactionService {
    private final UserRepository users;
    private final AccountRepository accounts;
    private final CategoryRepository categories;
    private final FinancialTransactionRepository transactions;
    private final AccountEntryRepository entries;
    private final TransactionRevisionRepository revisions;
    private final FinancialWriteRequestRepository writeRequests;
    private final TransactionDependencyRepository dependencies;
    private final TransactionCategoryHistoryRepository categoryHistory;
    private final RepaymentRepository repayments;
    private final LedgerBalanceService balances;
    private final ObjectMapper mapper;
    private final PersonalOperationReader personalOperations;
    private final GroupProjectionTransactionReader groupProjections;

    public TransactionService(UserRepository users, AccountRepository accounts, CategoryRepository categories,
                              FinancialTransactionRepository transactions, AccountEntryRepository entries,
                              TransactionRevisionRepository revisions, FinancialWriteRequestRepository writeRequests,
                              TransactionDependencyRepository dependencies, TransactionCategoryHistoryRepository categoryHistory,
                              RepaymentRepository repayments, LedgerBalanceService balances, ObjectMapper mapper,
                              PersonalOperationReader personalOperations, GroupProjectionTransactionReader groupProjections) {
        this.personalOperations = personalOperations;
        this.groupProjections = groupProjections;
        this.users = users;
        this.accounts = accounts;
        this.categories = categories;
        this.transactions = transactions;
        this.entries = entries;
        this.revisions = revisions;
        this.writeRequests = writeRequests;
        this.dependencies = dependencies;
        this.categoryHistory = categoryHistory;
        this.repayments = repayments;
        this.balances = balances;
        this.mapper = mapper;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TransactionResponse create(Long userId, String idempotencyKey, TransactionRequest request) {
        CanonicalPayload payload = payload("CREATE", null, request);
        User user = lockUser(userId);
        TransactionResponse replay = replay(userId, idempotencyKey, payload, TransactionResponse.class);
        if (replay != null) {
            return replay;
        }
        requireOrdinaryType(payload.type());
        Map<Long, BigDecimal> movements = movements(payload);
        Map<Long, Account> locked = lockAccounts(userId, movements.keySet());
        Category category = validateReferences(userId, payload, locked);
        ensureSufficient(userId, locked, movements);
        Instant now = Instant.now();
        FinancialTransaction transaction = new FinancialTransaction();
        transaction.setUser(user);
        transaction.setStatus(TransactionStatus.POSTED);
        transaction.setIdempotencyKey(idempotencyKey);
        transaction.setRevision(0);
        transaction.setCreatedAt(now);
        applyPayload(transaction, payload, locked, category, now);
        transactions.saveAndFlush(transaction);
        appendEntries(user, transaction, locked, movements, EntryKind.POST, 0, payload.transactionDate(), now);
        recordCategory(userId, transaction, category, now);
        TransactionResponse result = response(transaction);
        recordWrite(user, idempotencyKey, payload, result, now);
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TransactionResponse update(Long userId, Long transactionId, String idempotencyKey, TransactionRequest request) {
        CanonicalPayload payload = payload("UPDATE", transactionId, request);
        User user = lockUser(userId);
        TransactionResponse replay = replay(userId, idempotencyKey, payload, TransactionResponse.class);
        if (replay != null) {
            return replay;
        }
        requireOrdinaryType(payload.type());
        FinancialTransaction transaction = findForUpdate(userId, transactionId);
        ensureCorrectable(userId, transaction);
        Map<Long, BigDecimal> previous = currentMovements(userId, transaction);
        Map<Long, BigDecimal> updated = movements(payload);
        TreeSet<Long> accountIds = new TreeSet<>(previous.keySet());
        accountIds.addAll(updated.keySet());
        Map<Long, Account> locked = lockAccounts(userId, accountIds);
        Category category = validateReferences(userId, payload, locked);
        Map<Long, BigDecimal> net = negate(previous);
        updated.forEach((id, amount) -> net.merge(id, amount, BigDecimal::add));
        ensureSufficient(userId, locked, net);
        Instant now = Instant.now();
        saveRevision(user, transaction, now);
        int revision = transaction.getRevision() + 1;
        appendEntries(user, transaction, locked, negate(previous), EntryKind.CORRECTION_REVERSAL, revision,
                transaction.getTransactionDate(), now);
        appendEntries(user, transaction, locked, updated, EntryKind.CORRECTION_POST, revision, payload.transactionDate(), now);
        transaction.setRevision(revision);
        applyPayload(transaction, payload, locked, category, now);
        recordCategory(userId, transaction, category, now);
        TransactionResponse result = response(transaction);
        recordWrite(user, idempotencyKey, payload, result, now);
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TransactionResponse reverse(Long userId, Long transactionId, String idempotencyKey) {
        CanonicalPayload payload = new CanonicalPayload("REVERSE", transactionId, null, null, null,
                null, null, null, null, null, null, null);
        User user = lockUser(userId);
        TransactionResponse replay = replay(userId, idempotencyKey, payload, TransactionResponse.class);
        if (replay != null) {
            return replay;
        }
        FinancialTransaction transaction = findForUpdate(userId, transactionId);
        ensureCorrectable(userId, transaction);
        Map<Long, BigDecimal> previous = currentMovements(userId, transaction);
        Map<Long, Account> locked = lockAccounts(userId, previous.keySet());
        Map<Long, BigDecimal> compensating = negate(previous);
        ensureSufficient(userId, locked, compensating);
        Instant now = Instant.now();
        saveRevision(user, transaction, now);
        int revision = transaction.getRevision() + 1;
        appendEntries(user, transaction, locked, compensating, EntryKind.REVERSAL, revision,
                transaction.getTransactionDate(), now);
        transaction.setRevision(revision);
        transaction.setStatus(TransactionStatus.REVERSED);
        transaction.setUpdatedAt(now);
        TransactionResponse result = response(transaction);
        recordWrite(user, idempotencyKey, payload, result, now);
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RepaymentResponse postRepayment(Long userId, String idempotencyKey, RepaymentRequest request) {
        RepaymentPayload payload = new RepaymentPayload("REPAYMENT", request.getOriginalTransactionId(),
                request.getAmount().setScale(2, RoundingMode.UNNECESSARY), request.getAccountId(),
                request.getTransactionDate(), request.getDescription());
        User user = lockUser(userId);
        RepaymentResponse replay = replay(userId, idempotencyKey, payload, RepaymentResponse.class,
            ErrorCode.DUPLICATE_REPAYMENT_REQUEST);
        if (replay != null) return replay;
        FinancialTransaction original = transactions.findLockedByIdAndUserId(payload.originalTransactionId(), userId)
                .orElseThrow(() -> error(HttpStatus.NOT_FOUND, ErrorCode.ORIGINAL_TRANSACTION_NOT_FOUND, "Original transaction not found"));
        if (original.getType() != TransactionType.LEND && original.getType() != TransactionType.BORROW)
            throw error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_REPAYMENT_TRANSACTION, "Original transaction must be a loan");
        if (original.getStatus() != TransactionStatus.POSTED)
            throw error(HttpStatus.CONFLICT, ErrorCode.LOAN_ALREADY_REVERSED, "Original transaction is reversed");
        BigDecimal remaining = OutstandingCalculator.remaining(original.getAmount(), repayments.totalRepaid(userId, original.getId()));
        if (remaining.signum() == 0)
            throw error(HttpStatus.CONFLICT, ErrorCode.LOAN_ALREADY_SETTLED, "Loan is already settled");
        if (payload.amount().compareTo(remaining) > 0)
            throw error(HttpStatus.CONFLICT, ErrorCode.REPAYMENT_EXCEEDS_OUTSTANDING, "Repayment exceeds outstanding amount");
        Long personId = id(original.getPersonAccount());
        if (personId == null || personId.equals(payload.accountId()))
            throw error(HttpStatus.BAD_REQUEST, ErrorCode.REPAYMENT_ACCOUNT_INVALID, "Invalid repayment account");
        Map<Long, Account> locked = new LinkedHashMap<>();
        for (Long accountId : new TreeSet<>(List.of(personId, payload.accountId()))) {
            Account account = accounts.findLockedByIdAndUserId(accountId, userId).orElseThrow(() ->
                    error(HttpStatus.BAD_REQUEST, ErrorCode.REPAYMENT_ACCOUNT_INVALID, "Invalid repayment account"));
            locked.put(accountId, account);
        }
        Account money = locked.get(payload.accountId());
        Account person = locked.get(personId);
        if (money.getAccountGroup() != AccountGroup.MONEY || money.getStatus() != AccountStatus.ACTIVE)
            throw error(HttpStatus.BAD_REQUEST, ErrorCode.REPAYMENT_ACCOUNT_INVALID, "Repayment account must be an active money account");
        if (person.getAccountGroup() != AccountGroup.PERSON || person.getStatus() != AccountStatus.ACTIVE)
            throw error(HttpStatus.CONFLICT, ErrorCode.ACCOUNT_ARCHIVED, "Person account is unavailable or archived");
        boolean received = original.getType() == TransactionType.LEND;
        TransactionType type = received ? TransactionType.REPAYMENT_RECEIVED : TransactionType.REPAYMENT_MADE;
        CanonicalPayload posting = new CanonicalPayload("REPAYMENT", original.getId(), type, payload.amount(),
                payload.transactionDate(), received ? null : money.getId(), received ? money.getId() : null,
                personId, null, null, payload.description(), null);
        Map<Long, BigDecimal> amounts = movements(posting);
        ensureSufficient(userId, locked, amounts);
        Instant now = Instant.now();
        FinancialTransaction transaction = new FinancialTransaction();
        transaction.setUser(user);
        transaction.setStatus(TransactionStatus.POSTED);
        transaction.setIdempotencyKey(idempotencyKey);
        transaction.setRevision(0);
        transaction.setCreatedAt(now);
        applyPayload(transaction, posting, locked, null, now);
        transactions.saveAndFlush(transaction);
        appendEntries(user, transaction, locked, amounts, EntryKind.POST, 0, payload.transactionDate(), now);
        Repayment repayment = new Repayment();
        repayment.setUser(user);
        repayment.setOriginalTransaction(original);
        repayment.setRepaymentTransaction(transaction);
        repayment.setAmount(payload.amount());
        repayment.setTransactionDate(payload.transactionDate());
        repayment.setDescription(payload.description());
        repayment.setCreatedAt(now);
        repayments.saveAndFlush(repayment);
        dependencies.record(userId, original.getId(), "REPAYMENT", repayment.getId().toString(), now);
        dependencies.record(userId, transaction.getId(), "REPAYMENT_CHILD", repayment.getId().toString(), now);
        RepaymentResponse result = new RepaymentResponse(repayment.getId(), original.getId(), transaction.getId(),
                type, payload.amount(), money.getId(), personId, payload.transactionDate(), payload.description(), now);
        recordWrite(user, idempotencyKey, payload, result, now);
        return result;
    }

    @Transactional(readOnly = true)
    public TransactionResponse get(Long userId, Long transactionId) {
        return enrich(userId, List.of(response(transactions.findByIdAndUserId(transactionId, userId)
                .orElseThrow(this::notFound)))).getFirst();
    }

    /** Adds only the owner's personal-operation classification and group-projection provenance. */
    private List<TransactionResponse> enrich(Long userId, List<TransactionResponse> rows) {
        List<Long> operationIds = rows.stream().filter(row -> row.type() == TransactionType.ON_BEHALF)
                .map(TransactionResponse::id).toList();
        List<Long> paymentIds = rows.stream().filter(row -> row.type() == TransactionType.DEBT_PAYMENT)
                .map(TransactionResponse::id).toList();
        List<Long> groupIds = rows.stream().filter(row -> row.type() == TransactionType.GROUP_EXPENSE
                || row.type() == TransactionType.GROUP_SETTLEMENT).map(TransactionResponse::id).toList();
        if (operationIds.isEmpty() && paymentIds.isEmpty() && groupIds.isEmpty()) return rows;
        Map<Long, Classification> views = operationIds.isEmpty() && paymentIds.isEmpty()
                ? Map.of() : personalOperations.classify(userId, operationIds, paymentIds);
        Map<Long, GroupSource> sources = groupProjections.sources(userId, groupIds);
        return rows.stream().map(row -> {
            Classification view = views.get(row.id());
            TransactionResponse result = view == null ? row
                    : row.withOperation(view.operationId(), view.ownExpenseAmount(), view.components());
            GroupSource source = sources.get(row.id());
            return source == null ? result : result.withGroupSource(source);
        }).toList();
    }

    @Transactional(readOnly = true)
    public TransactionPage list(Long userId, String typeValue, Long accountId, Long categoryId, LocalDate fromDate,
                                LocalDate toDate, BigDecimal minAmount, BigDecimal maxAmount, String search, Pageable pageable) {
        TransactionType type = typeValue == null ? null : parseType(typeValue);
        if ((fromDate != null && toDate != null && fromDate.isAfter(toDate))
                || (minAmount != null && minAmount.signum() < 0) || (maxAmount != null && maxAmount.signum() < 0)
                || (minAmount != null && maxAmount != null && minAmount.compareTo(maxAmount) > 0)) {
            throw error(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "Invalid transaction filters");
        }
        Specification<FinancialTransaction> specification = (root, query, builder) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(builder.equal(root.get("user").get("id"), userId));
            if (type != null) predicates.add(builder.equal(root.get("type"), type));
                if (accountId != null) {
                Subquery<Long> accountEntries = query.subquery(Long.class);
                Root<AccountEntry> entry = accountEntries.from(AccountEntry.class);
                accountEntries.select(entry.get("id")).where(builder.equal(entry.get("user").get("id"), userId),
                    builder.equal(entry.get("account").get("id"), accountId),
                    builder.equal(entry.get("transaction").get("id"), root.get("id")));
                predicates.add(builder.exists(accountEntries));
                }
            if (categoryId != null) predicates.add(builder.equal(root.get("category").get("id"), categoryId));
            if (fromDate != null) predicates.add(builder.greaterThanOrEqualTo(root.get("transactionDate"), fromDate));
            if (toDate != null) predicates.add(builder.lessThanOrEqualTo(root.get("transactionDate"), toDate));
            if (minAmount != null) predicates.add(builder.greaterThanOrEqualTo(root.get("amount"), minAmount));
            if (maxAmount != null) predicates.add(builder.lessThanOrEqualTo(root.get("amount"), maxAmount));
            if (search != null && !search.isBlank()) {
                String escaped = search.strip().toLowerCase(Locale.ROOT).replace("\\", "\\\\")
                        .replace("%", "\\%").replace("_", "\\_");
                predicates.add(builder.or(builder.like(builder.lower(root.get("description")), "%" + escaped + "%", '\\'),
                        builder.like(builder.lower(root.get("notes")), "%" + escaped + "%", '\\')));
            }
            return builder.and(predicates.toArray(Predicate[]::new));
        };
        Page<FinancialTransaction> page = transactions.findAll(specification, pageable);
        return new TransactionPage(enrich(userId, page.getContent().stream().map(this::response).toList()), page.getNumber(),
                page.getSize(), page.getTotalElements(), page.getTotalPages());
    }

    private CanonicalPayload payload(String operation, Long transactionId, TransactionRequest request) {
        TransactionType type = parseType(request.getType());
        Long source = request.getSourceAccountId();
        Long destination = request.getDestinationAccountId();
        Long person = request.getPersonAccountId();
        Long category = request.getCategoryId();
        switch (type) {
            case EXPENSE, LEND -> {
                if (source == null) throw error(HttpStatus.BAD_REQUEST, ErrorCode.MONEY_ACCOUNT_REQUIRED, "Source money account is required");
                if (destination != null) throw error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_DESTINATION_ACCOUNT, "Destination account is not allowed");
            }
            case INCOME, BORROW -> {
                if (destination == null) throw error(HttpStatus.BAD_REQUEST, ErrorCode.MONEY_ACCOUNT_REQUIRED, "Destination money account is required");
                if (source != null) throw error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_SOURCE_ACCOUNT, "Source account is not allowed");
            }
            case TRANSFER -> {
                if (source == null) throw error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_SOURCE_ACCOUNT, "Source money account is required");
                if (destination == null) throw error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_DESTINATION_ACCOUNT, "Destination money account is required");
                if (source.equals(destination)) throw error(HttpStatus.BAD_REQUEST, ErrorCode.SAME_ACCOUNT_TRANSFER, "Transfer accounts must differ");
            }
            case REPAYMENT_RECEIVED, REPAYMENT_MADE -> throw error(HttpStatus.BAD_REQUEST,
                    ErrorCode.INVALID_TRANSACTION_TYPE, "Repayments must use the repayment API");
            case ON_BEHALF -> throw error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_TRANSACTION_TYPE,
                    "Payments on behalf must use the personal expense operation API");
            case DEBT_PAYMENT -> throw error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_TRANSACTION_TYPE,
                    "Personal debt payments must use the personal debt API");
            // These payloads must remain canonicalizable for replay of previously committed requests.
            case GROUP_EXPENSE, GROUP_SETTLEMENT -> { }
        }
        if (type == TransactionType.LEND || type == TransactionType.BORROW) {
            if (person == null) throw error(HttpStatus.BAD_REQUEST, ErrorCode.PERSON_ACCOUNT_REQUIRED, "Person account is required");
            if (category != null) throw error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_CATEGORY, "Category is not allowed for this transaction");
        } else {
            if (person != null) throw error(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "Person account is not allowed");
            if (request.getDueDate() != null) throw error(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "Due date is not allowed");
            if ((type == TransactionType.EXPENSE || type == TransactionType.INCOME) && category == null)
                throw error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_CATEGORY, "Category is required");
            if (type == TransactionType.TRANSFER && category != null)
                throw error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_CATEGORY, "Category is not allowed for transfers");
        }
        return new CanonicalPayload(operation, transactionId, type, request.getAmount().setScale(2, RoundingMode.UNNECESSARY),
                request.getTransactionDate(), source, destination, person, category, request.getDueDate(),
                request.getDescription(), request.getNotes());
    }

    private Map<Long, BigDecimal> movements(CanonicalPayload payload) {
        Map<Long, BigDecimal> amounts = new LinkedHashMap<>();
        switch (payload.type()) {
            case EXPENSE -> amounts.put(payload.source(), payload.amount().negate());
            case INCOME -> amounts.put(payload.destination(), payload.amount());
            case LEND -> {
                amounts.put(payload.source(), payload.amount().negate());
                amounts.put(payload.person(), payload.amount());
            }
            case BORROW -> {
                amounts.put(payload.destination(), payload.amount());
                amounts.put(payload.person(), payload.amount().negate());
            }
            case TRANSFER -> {
                amounts.put(payload.source(), payload.amount().negate());
                amounts.put(payload.destination(), payload.amount());
            }
            case REPAYMENT_RECEIVED -> {
                amounts.put(payload.destination(), payload.amount());
                amounts.put(payload.person(), payload.amount().negate());
            }
            case REPAYMENT_MADE -> {
                amounts.put(payload.source(), payload.amount().negate());
                amounts.put(payload.person(), payload.amount());
            }
        }
        return amounts;
    }

    private Map<Long, Account> lockAccounts(Long userId, Collection<Long> accountIds) {
        Map<Long, Account> locked = new LinkedHashMap<>();
        for (Long accountId : new TreeSet<>(accountIds)) {
            Account account = accounts.findLockedByIdAndUserId(accountId, userId).orElseThrow(() ->
                    error(HttpStatus.NOT_FOUND, ErrorCode.ACCOUNT_NOT_FOUND, "Account not found"));
            locked.put(accountId, account);
        }
        return locked;
    }

    private Category validateReferences(Long userId, CanonicalPayload payload, Map<Long, Account> locked) {
        for (Account account : locked.values()) {
            if ((account.getId().equals(payload.source()) || account.getId().equals(payload.destination())
                    || account.getId().equals(payload.person())) && account.getStatus() != AccountStatus.ACTIVE) {
                throw error(HttpStatus.CONFLICT, ErrorCode.ACCOUNT_ARCHIVED, "Account is archived");
            }
        }
        if (payload.source() != null && locked.get(payload.source()).getAccountGroup() != AccountGroup.MONEY)
            throw error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_SOURCE_ACCOUNT, "Source must be a money account");
        if (payload.destination() != null && locked.get(payload.destination()).getAccountGroup() != AccountGroup.MONEY)
            throw error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_DESTINATION_ACCOUNT, "Destination must be a money account");
        if (payload.person() != null && locked.get(payload.person()).getAccountGroup() != AccountGroup.PERSON)
            throw error(HttpStatus.BAD_REQUEST, ErrorCode.PERSON_ACCOUNT_REQUIRED, "Person account is required");
        if (payload.category() == null) return null;
        Category category = categories.findLockedByIdAndUserId(payload.category(), userId).orElseThrow(() ->
                error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_CATEGORY, "Invalid category"));
        if (category.getStatus() != CategoryStatus.ACTIVE)
            throw error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_CATEGORY, "Category is inactive");
        CategoryType expected = payload.type() == TransactionType.EXPENSE ? CategoryType.EXPENSE : CategoryType.INCOME;
        if (category.getType() != expected)
            throw error(HttpStatus.BAD_REQUEST, ErrorCode.CATEGORY_TYPE_MISMATCH, "Category type does not match transaction");
        return category;
    }

    private void ensureSufficient(Long userId, Map<Long, Account> locked, Map<Long, BigDecimal> movements) {
        for (Map.Entry<Long, BigDecimal> movement : movements.entrySet()) {
            Account account = locked.get(movement.getKey());
            if (account.getAccountGroup() == AccountGroup.MONEY) {
                BigDecimal balance = balances.balance(userId, account);
                if (balance.add(movement.getValue()).signum() < 0)
                    throw error(HttpStatus.CONFLICT, ErrorCode.INSUFFICIENT_BALANCE, "Insufficient account balance");
            }
        }
    }

    private Map<Long, BigDecimal> currentMovements(Long userId, FinancialTransaction transaction) {
        EntryKind kind = transaction.getRevision() == 0 ? EntryKind.POST : EntryKind.CORRECTION_POST;
        List<AccountEntry> current = entries.findByUserIdAndTransactionIdAndRevisionAndEntryKind(
                userId, transaction.getId(), transaction.getRevision(), kind);
        Map<Long, BigDecimal> actual = new LinkedHashMap<>();
        current.forEach(entry -> actual.put(entry.getAccount().getId(), entry.getSignedAmount()));
        CanonicalPayload previous = new CanonicalPayload("CHECK", transaction.getId(), transaction.getType(), transaction.getAmount(),
                transaction.getTransactionDate(), id(transaction.getSourceAccount()), id(transaction.getDestinationAccount()),
                id(transaction.getPersonAccount()), categoryId(transaction.getCategory()), transaction.getDueDate(),
                transaction.getDescription(), transaction.getNotes());
        Map<Long, BigDecimal> expected = movements(previous);
        if (actual.size() != expected.size() || expected.entrySet().stream().anyMatch(entry ->
                !actual.containsKey(entry.getKey()) || actual.get(entry.getKey()).compareTo(entry.getValue()) != 0)) {
            throw new IllegalStateException("Transaction ledger does not match its current revision");
        }
        return actual;
    }

    private Map<Long, BigDecimal> negate(Map<Long, BigDecimal> values) {
        Map<Long, BigDecimal> result = new LinkedHashMap<>();
        values.forEach((id, amount) -> result.put(id, amount.negate()));
        return result;
    }

    private void appendEntries(User user, FinancialTransaction transaction, Map<Long, Account> locked,
                               Map<Long, BigDecimal> movements, EntryKind kind, int revision,
                               LocalDate effectiveDate, Instant now) {
        for (Map.Entry<Long, BigDecimal> movement : movements.entrySet()) {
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

    private void applyPayload(FinancialTransaction transaction, CanonicalPayload payload, Map<Long, Account> locked,
                              Category category, Instant now) {
        transaction.setType(payload.type());
        transaction.setAmount(payload.amount());
        transaction.setTransactionDate(payload.transactionDate());
        transaction.setSourceAccount(locked.get(payload.source()));
        transaction.setDestinationAccount(locked.get(payload.destination()));
        transaction.setPersonAccount(locked.get(payload.person()));
        transaction.setCategory(category);
        transaction.setDueDate(payload.dueDate());
        transaction.setDescription(payload.description());
        transaction.setNotes(payload.notes());
        transaction.setUpdatedAt(now);
    }

    private void ensureCorrectable(Long userId, FinancialTransaction transaction) {
        if (transaction.getStatus() == TransactionStatus.REVERSED)
            throw error(HttpStatus.CONFLICT, ErrorCode.TRANSACTION_ALREADY_REVERSED, "Transaction is already reversed");
        if (transaction.getType() == TransactionType.REPAYMENT_RECEIVED || transaction.getType() == TransactionType.REPAYMENT_MADE
            || transaction.getType() == TransactionType.ON_BEHALF || transaction.getType() == TransactionType.DEBT_PAYMENT
            || transaction.getType() == TransactionType.GROUP_EXPENSE || transaction.getType() == TransactionType.GROUP_SETTLEMENT
            || dependencies.exists(userId, transaction.getId()))
            throw error(HttpStatus.CONFLICT, ErrorCode.TRANSACTION_HAS_DEPENDENCIES, "Transaction has financial dependencies");
    }

    private void saveRevision(User user, FinancialTransaction transaction, Instant now) {
        TransactionRevision revision = new TransactionRevision();
        revision.setUser(user);
        revision.setTransaction(transaction);
        revision.setRevision(transaction.getRevision());
        revision.setSnapshot(mapper.writeValueAsString(response(transaction)));
        revision.setCreatedAt(now);
        revisions.save(revision);
    }

    private void recordCategory(Long userId, FinancialTransaction transaction, Category category, Instant now) {
        if (category != null) categoryHistory.record(userId, transaction.getId(), category.getId(), now);
    }

    private <T> T replay(Long userId, String key, Object payload, Class<T> responseType) {
        return replay(userId, key, payload, responseType, ErrorCode.IDEMPOTENCY_PAYLOAD_MISMATCH);
    }

    private <T> T replay(Long userId, String key, Object payload, Class<T> responseType, ErrorCode mismatchCode) {
        validateKey(key);
        FinancialWriteRequest previous = writeRequests.findByUserIdAndKeyHash(userId, hash(key)).orElse(null);
        if (previous == null) return null;
        if (previous.getFormatVersion() != 0 || !previous.getPayloadHash().equals(hash(mapper.writeValueAsString(payload))))
            throw error(HttpStatus.CONFLICT, mismatchCode, "Idempotency key was already used for a different request");
        return mapper.readValue(previous.getResponseBody(), responseType);
    }

    private void recordWrite(User user, String key, Object payload, Object result, Instant now) {
        FinancialWriteRequest record = new FinancialWriteRequest();
        record.setUser(user);
        record.setKeyHash(hash(key));
        record.setPayloadHash(hash(mapper.writeValueAsString(payload)));
        record.setResponseBody(mapper.writeValueAsString(result));
        record.setCreatedAt(now);
        writeRequests.saveAndFlush(record);
    }

    private void validateKey(String key) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,128}"))
            throw error(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "A valid Idempotency-Key is required");
    }

    private String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    private TransactionType parseType(String value) {
        try {
            return TransactionType.valueOf(value);
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_TRANSACTION_TYPE, "Invalid transaction type");
        }
    }

    private void requireOrdinaryType(TransactionType type) {
        switch (type) {
            case EXPENSE, INCOME, LEND, BORROW, TRANSFER -> { }
            default -> throw error(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_TRANSACTION_TYPE,
                    "This transaction type must use its dedicated financial workflow");
        }
    }

    private User lockUser(Long userId) {
        return users.findByIdForUpdate(userId).orElseThrow(() ->
                error(HttpStatus.FORBIDDEN, ErrorCode.TRANSACTION_ACCESS_DENIED, "Access denied"));
    }

    private FinancialTransaction findForUpdate(Long userId, Long transactionId) {
        return transactions.findLockedByIdAndUserId(transactionId, userId).orElseThrow(this::notFound);
    }

    private TransactionResponse response(FinancialTransaction transaction) {
        return new TransactionResponse(transaction.getId(), transaction.getType(), transaction.getAmount(),
                transaction.getTransactionDate(), id(transaction.getSourceAccount()), id(transaction.getDestinationAccount()),
                id(transaction.getPersonAccount()), categoryId(transaction.getCategory()), transaction.getDueDate(),
                transaction.getDescription(), transaction.getNotes(), transaction.getStatus(), transaction.getRevision(),
                transaction.getCreatedAt(), transaction.getUpdatedAt());
    }

    private Long id(Account account) {
        return account == null ? null : account.getId();
    }

    private Long categoryId(Category category) {
        return category == null ? null : category.getId();
    }

    private ApiException notFound() {
        return error(HttpStatus.NOT_FOUND, ErrorCode.TRANSACTION_NOT_FOUND, "Transaction not found");
    }

    private ApiException error(HttpStatus status, ErrorCode code, String message) {
        return new ApiException(status, code, message);
    }

    private record CanonicalPayload(String operation, Long transactionId, TransactionType type, BigDecimal amount,
                                    LocalDate transactionDate, Long source, Long destination, Long person, Long category,
                                    LocalDate dueDate, String description, String notes) {}

    private record RepaymentPayload(String operation, Long originalTransactionId, BigDecimal amount, Long accountId,
                                    LocalDate transactionDate, String description) {}
}