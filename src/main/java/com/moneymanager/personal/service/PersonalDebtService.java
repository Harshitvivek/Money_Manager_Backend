package com.moneymanager.personal.service;

import com.moneymanager.account.entity.Account;
import com.moneymanager.account.entity.AccountGroup;
import com.moneymanager.account.entity.AccountStatus;
import com.moneymanager.account.repository.AccountRepository;
import com.moneymanager.account.service.LedgerBalanceService;
import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.personal.dto.PersonalDebtPaymentRequest;
import com.moneymanager.personal.dto.PersonalDebtResponses.*;
import com.moneymanager.personal.entity.*;
import com.moneymanager.personal.repository.PersonalDebtEventRepository;
import com.moneymanager.personal.repository.PersonalDebtOriginRepository;
import com.moneymanager.personal.repository.PersonalDebtPaymentRepository;
import com.moneymanager.repayment.dto.RepaymentResponses.OutstandingResponse;
import com.moneymanager.repayment.service.RepaymentService;
import com.moneymanager.transaction.entity.*;
import com.moneymanager.transaction.repository.AccountEntryRepository;
import com.moneymanager.transaction.repository.FinancialTransactionRepository;
import com.moneymanager.transaction.repository.TransactionDependencyRepository;
import com.moneymanager.transaction.service.FinancialIdempotencyStore;
import com.moneymanager.transaction.service.FinancialIdempotencyStore.StoredResponse;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Direct-personal debt positions created by payments on behalf: listing (with legacy loan references), history and
 * private settlement against an owned money account. Lock order: user, origin, then accounts by ascending ID.
 * Personal counterparties need not have app accounts, so a payment posts immediately without confirmation.
 */
@Service
public class PersonalDebtService {
    public static final String PAYMENT_OPERATION = "PERSONAL_DEBT_PAYMENT_CREATE";
    private static final String PAYMENT_SCHEMA = "personal-debt-payment.create.v1";
    private static final Pattern ORIGIN_REF = Pattern.compile("origin:([1-9][0-9]{0,17})");
    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2);
    private final UserRepository users;
    private final AccountRepository accounts;
    private final FinancialTransactionRepository transactions;
    private final AccountEntryRepository entries;
    private final PersonalDebtOriginRepository origins;
    private final PersonalDebtEventRepository events;
    private final PersonalDebtPaymentRepository payments;
    private final TransactionDependencyRepository dependencies;
    private final LedgerBalanceService balances;
    private final FinancialIdempotencyStore idempotency;
    private final RepaymentService repayments;

    public PersonalDebtService(UserRepository users, AccountRepository accounts, FinancialTransactionRepository transactions,
                               AccountEntryRepository entries, PersonalDebtOriginRepository origins,
                               PersonalDebtEventRepository events, PersonalDebtPaymentRepository payments,
                               TransactionDependencyRepository dependencies, LedgerBalanceService balances,
                               FinancialIdempotencyStore idempotency, RepaymentService repayments) {
        this.users = users;
        this.accounts = accounts;
        this.transactions = transactions;
        this.entries = entries;
        this.origins = origins;
        this.events = events;
        this.payments = payments;
        this.dependencies = dependencies;
        this.balances = balances;
        this.idempotency = idempotency;
        this.repayments = repayments;
    }

    public record DirectTotals(BigDecimal receivable, BigDecimal payable) {}

    /** Sum of positive and (negated) negative direct-personal positions; one statement. */
    @Transactional(readOnly = true)
    public DirectTotals directTotals(Long userId) {
        BigDecimal receivable = ZERO;
        BigDecimal payable = ZERO;
        for (Object[] row : events.positionsForUser(userId)) {
            BigDecimal signed = (BigDecimal) row[1];
            if (signed.signum() > 0) receivable = receivable.add(signed);
            else payable = payable.add(signed.negate());
        }
        return new DirectTotals(receivable, payable);
    }

    @Transactional(readOnly = true)
    public PersonalDebtPage list(Long userId, Long personAccountId, String statusValue, String originKindValue,
                                 int page, int size) {
        if (page < 0 || size < 1 || size > 100)
            throw validation("page", "Page must be at least 0 and size between 1 and 100");
        Boolean open = statusValue == null ? null : switch (statusValue) {
            case "OPEN" -> true;
            case "SETTLED" -> false;
            default -> throw validation("status", "Status must be OPEN or SETTLED");
        };
        OriginKind originKind;
        try {
            originKind = originKindValue == null ? null : OriginKind.valueOf(originKindValue);
        } catch (IllegalArgumentException exception) {
            throw validation("originKind", "Origin kind must be DIRECT, GROUP or LEGACY_LOAN");
        }
        List<PersonalDebt> all = new ArrayList<>();
        if (originKind == null || originKind == OriginKind.DIRECT) {
            Map<Long, Object[]> positions = new HashMap<>();
            events.positionsForUser(userId).forEach(row -> positions.put((Long) row[0], row));
            for (PersonalDebtOrigin origin : origins.findAllForUser(userId)) {
                if (personAccountId != null && !personAccountId.equals(origin.getPersonAccount().getId())) continue;
                Object[] row = positions.get(origin.getId());
                all.add(direct(origin, row == null ? ZERO : (BigDecimal) row[1], row == null ? ZERO : (BigDecimal) row[2]));
            }
        }
        if (originKind == null || originKind == OriginKind.LEGACY_LOAN) {
            for (OutstandingResponse loan : repayments.outstanding(userId, null, personAccountId, null, null, null,
                    Pageable.unpaged()).items()) {
                BigDecimal signed = loan.type() == TransactionType.LEND ? loan.remainingAmount() : loan.remainingAmount().negate();
                all.add(new PersonalDebt("loan:" + loan.originalTransactionId(), OriginKind.LEGACY_LOAN, null,
                        loan.originalTransactionId(), loan.personAccountId(), loan.personAccountName(), null, null, null,
                        null, direction(signed), loan.originalAmount(), signed, loan.transactionDate()));
            }
        }
        List<PersonalDebt> filtered = all.stream()
                .filter(debt -> open == null || open == (debt.signedOutstanding().signum() != 0))
                .sorted(Comparator.comparing(PersonalDebt::transactionDate).reversed()
                        .thenComparing(PersonalDebt::originKind)
                        .thenComparing(PersonalDebt::transactionId, Comparator.reverseOrder())
                        .thenComparing(PersonalDebt::debtRef))
                .toList();
        int from = (int) Math.min((long) page * size, filtered.size());
        int to = Math.min(from + size, filtered.size());
        return new PersonalDebtPage(filtered.subList(from, to), page, size, filtered.size(),
                (filtered.size() + size - 1) / size);
    }

    @Transactional(readOnly = true)
    public PersonalDebtDetail get(Long userId, String debtRef) {
        Long originId = originId(debtRef);
        PersonalDebtOrigin origin = origins.findForUser(userId, originId).orElseThrow(PersonalDebtService::notFound);
        Map<Long, Long> paymentByEvent = new HashMap<>();
        payments.findForOrigin(userId, originId).forEach(payment -> paymentByEvent.put(payment.getEvent().getId(), payment.getId()));
        List<DebtEvent> history = events.findForOrigin(userId, originId).stream()
                .map(event -> new DebtEvent(event.getEventKind(), event.getSignedAmount(), event.getPositionRevision(),
                        event.getOperationRevision(), event.getTransaction().getId(), paymentByEvent.get(event.getId()),
                        event.getEffectiveDate(), event.getCreatedAt()))
                .toList();
        return new PersonalDebtDetail(debt(userId, origin), history);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public StoredResponse pay(Long userId, String idempotencyKey, String debtRef, PersonalDebtPaymentRequest request) {
        FinancialIdempotencyStore.validateKey(idempotencyKey);
        Long originId = originId(debtRef);
        PaymentPayload payload = validate(originId, request);
        String fingerprint = idempotency.fingerprint(payload);
        User user = users.findByIdForUpdate(userId).orElseThrow(() ->
                new ApiException(HttpStatus.FORBIDDEN, ErrorCode.TRANSACTION_ACCESS_DENIED, "Access denied"));
        var replay = idempotency.replay(userId, idempotencyKey, PAYMENT_OPERATION, fingerprint);
        if (replay.isPresent()) return replay.get();

        PersonalDebtOrigin origin = origins.findLocked(userId, originId).orElseThrow(PersonalDebtService::notFound);
        if (payload.expectedRevision() != origin.getPositionRevision())
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.REVISION_CONFLICT, "The debt changed; reload and retry",
                    Map.of("expectedRevision", "Current revision is " + origin.getPositionRevision()));
        BigDecimal outstanding = position(userId, originId)[0];
        if (outstanding.signum() == 0)
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.REPAYMENT_EXCEEDS_OUTSTANDING, "Debt is already settled");
        if (payload.amount().compareTo(outstanding.abs()) > 0)
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.REPAYMENT_EXCEEDS_OUTSTANDING,
                    "Payment exceeds outstanding amount");
        Long personId = origin.getPersonAccount().getId();
        if (personId.equals(payload.moneyAccountId())) throw invalidMoneyAccount();
        Map<Long, Account> locked = new LinkedHashMap<>();
        for (Long accountId : new TreeSet<>(List.of(personId, payload.moneyAccountId()))) {
            locked.put(accountId, accounts.findLockedByIdAndUserId(accountId, userId)
                    .orElseThrow(PersonalDebtService::invalidMoneyAccount));
        }
        Account money = locked.get(payload.moneyAccountId());
        Account person = locked.get(personId);
        if (money.getAccountGroup() != AccountGroup.MONEY || money.getStatus() != AccountStatus.ACTIVE)
            throw invalidMoneyAccount();
        if (person.getStatus() != AccountStatus.ACTIVE)
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.ACCOUNT_ARCHIVED, "Person account is archived");
        boolean received = outstanding.signum() > 0;
        BigDecimal moneyDelta = received ? payload.amount() : payload.amount().negate();
        if (!received && balances.balance(userId, money).add(moneyDelta).signum() < 0)
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.INSUFFICIENT_BALANCE, "Insufficient account balance");

        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        FinancialTransaction transaction = new FinancialTransaction();
        transaction.setUser(user);
        transaction.setType(TransactionType.DEBT_PAYMENT);
        transaction.setAmount(payload.amount());
        transaction.setTransactionDate(payload.transactionDate());
        transaction.setSourceAccount(received ? null : money);
        transaction.setDestinationAccount(received ? money : null);
        transaction.setPersonAccount(person);
        transaction.setDescription(payload.description());
        transaction.setStatus(TransactionStatus.POSTED);
        transaction.setIdempotencyKey(idempotencyKey);
        transaction.setRevision(0);
        transaction.setCreatedAt(now);
        transaction.setUpdatedAt(now);
        transactions.saveAndFlush(transaction);
        for (Account account : locked.values()) {
            AccountEntry entry = new AccountEntry();
            entry.setUser(user);
            entry.setTransaction(transaction);
            entry.setAccount(account);
            entry.setSignedAmount(account == money ? moneyDelta : moneyDelta.negate());
            entry.setRevision(0);
            entry.setEntryKind(EntryKind.POST);
            entry.setEffectiveDate(payload.transactionDate());
            entry.setCreatedAt(now);
            entries.saveAndFlush(entry);
        }
        int position = origin.getPositionRevision() + 1;
        PersonalDebtEvent event = new PersonalDebtEvent();
        event.setUser(user);
        event.setOrigin(origin);
        event.setOperation(origin.getOperation());
        event.setOperationRevision(origin.getOperation().getRevision());
        event.setTransaction(transaction);
        event.setEventKind(DebtEventKind.PAYMENT);
        event.setSignedAmount(moneyDelta.negate());
        event.setPositionRevision(position);
        event.setEffectiveDate(payload.transactionDate());
        event.setCreatedAt(now);
        events.saveAndFlush(event);
        origin.setPositionRevision(position);
        origin.setUpdatedAt(now);
        origins.saveAndFlush(origin);
        PersonalDebtPayment payment = new PersonalDebtPayment();
        payment.setUser(user);
        payment.setOrigin(origin);
        payment.setEvent(event);
        payment.setTransaction(transaction);
        payment.setMoneyAccount(money);
        payment.setDirection(received ? DebtPaymentDirection.RECEIVED : DebtPaymentDirection.MADE);
        payment.setAmount(payload.amount());
        payment.setTransactionDate(payload.transactionDate());
        payment.setDescription(payload.description());
        payment.setPositionRevision(position);
        payment.setCreatedAt(now);
        payments.saveAndFlush(payment);
        dependencies.record(userId, transaction.getId(), "PERSONAL_DEBT_PAYMENT", payment.getId().toString(), now);

        DebtPaymentResponse result = new DebtPaymentResponse(payment.getId(), PersonalOperationReader.debtRef(originId),
                transaction.getId(), payment.getDirection(), payload.amount(), money.getId(), personId,
                payload.transactionDate(), payload.description(), position, debt(userId, origin), now);
        return idempotency.record(user, idempotencyKey, PAYMENT_OPERATION, fingerprint, HttpStatus.CREATED.value(),
                ApiResponse.success(result), now);
    }

    /** Parses an owner-scoped debt reference; legacy and group references are redirected, never resolved here. */
    static Long originId(String debtRef) {
        if (debtRef != null && debtRef.startsWith("loan:"))
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.USE_LEGACY_REPAYMENT,
                    "Legacy loans are settled through the repayment API");
        if (debtRef != null && debtRef.startsWith("group-origin:"))
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.USE_GROUP_SETTLEMENT,
                    "Group debts are settled through group settlement");
        var matcher = debtRef == null ? null : ORIGIN_REF.matcher(debtRef);
        if (matcher == null || !matcher.matches()) throw notFound();
        return Long.parseLong(matcher.group(1));
    }

    private PersonalDebt debt(Long userId, PersonalDebtOrigin origin) {
        BigDecimal[] position = position(userId, origin.getId());
        return direct(origin, position[0], position[1]);
    }

    /** {signed outstanding, signed basis} of one origin. */
    private BigDecimal[] position(Long userId, Long originId) {
        List<Object[]> rows = events.position(userId, originId);
        if (rows.isEmpty()) return new BigDecimal[] {ZERO, ZERO};
        return new BigDecimal[] {(BigDecimal) rows.getFirst()[1], (BigDecimal) rows.getFirst()[2]};
    }

    private PersonalDebt direct(PersonalDebtOrigin origin, BigDecimal signed, BigDecimal basis) {
        PersonalOperation operation = origin.getOperation();
        return new PersonalDebt(PersonalOperationReader.debtRef(origin.getId()), OriginKind.DIRECT, operation.getId(),
                operation.getTransaction().getId(), origin.getPersonAccount().getId(), origin.getPersonAccount().getName(),
                null, null, origin.getPositionRevision(), operation.getRevision(), direction(signed), basis.abs(), signed,
                operation.getTransactionDate());
    }

    private static DebtDirection direction(BigDecimal signed) {
        return signed.signum() > 0 ? DebtDirection.RECEIVABLE : signed.signum() < 0 ? DebtDirection.PAYABLE : DebtDirection.SETTLED;
    }

    private PaymentPayload validate(Long originId, PersonalDebtPaymentRequest request) {
        Map<String, String> errors = new LinkedHashMap<>(request.rejectedFields());
        if (request.getExpectedRevision() == null || request.getExpectedRevision() < 0)
            errors.put("expectedRevision", "Expected revision is required");
        if (request.getMoneyAccountId() == null) errors.put("moneyAccountId", "Money account is required");
        if (request.getTransactionDate() == null) errors.put("transactionDate", "Transaction date is required");
        String description = request.getDescription() == null ? null : request.getDescription().strip();
        if (description != null && description.isEmpty()) description = null;
        if (description != null && description.length() > 500) errors.put("description", "Description must be at most 500 characters");
        if (!errors.isEmpty())
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, "Request validation failed", errors);
        BigDecimal amount = PersonalOperationService.amount("amount", request.getAmount(), false);
        return new PaymentPayload(PAYMENT_SCHEMA, PersonalOperationReader.debtRef(originId), request.getExpectedRevision(),
                amount, request.getMoneyAccountId(), request.getTransactionDate(), description);
    }

    private static ApiException validation(String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, "Request validation failed",
                Map.of(field, message));
    }

    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.PERSONAL_DEBT_NOT_FOUND, "Personal debt not found");
    }

    private static ApiException invalidMoneyAccount() {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.REPAYMENT_ACCOUNT_INVALID,
                "Payment account must be an active money account", Map.of("moneyAccountId", "Must be an active money account"));
    }

    /** Versioned canonical payload used only for the idempotency fingerprint; never change v1 semantics. */
    record PaymentPayload(String schema, String debtRef, int expectedRevision, BigDecimal amount, Long moneyAccountId,
                          LocalDate transactionDate, String description) {}
}
