package com.moneymanager.account.service;

import com.moneymanager.account.dto.AccountRequests.CreateAccount;
import com.moneymanager.account.dto.AccountRequests.UpdateAccount;
import com.moneymanager.account.dto.AccountResponses.*;
import com.moneymanager.account.entity.Account;
import com.moneymanager.account.entity.AccountGroup;
import com.moneymanager.account.entity.AccountStatus;
import com.moneymanager.account.entity.AccountType;
import com.moneymanager.account.repository.AccountRepository;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import com.moneymanager.transaction.entity.AccountEntry;
import com.moneymanager.transaction.repository.AccountEntryRepository;
import jakarta.persistence.criteria.Predicate;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountService {
    private final AccountRepository accounts;
    private final UserRepository users;
    private final AccountEntryRepository entries;
    private final LedgerBalanceService balances;

    public AccountService(AccountRepository accounts, UserRepository users, AccountEntryRepository entries,
                          LedgerBalanceService balances) {
        this.accounts = accounts;
        this.users = users;
        this.entries = entries;
        this.balances = balances;
    }

    @Transactional
    public AccountResponse create(Long userId, CreateAccount request) {
        AccountGroup group = parseGroup(request.getAccountGroup(), true);
        AccountType type = parseType(request.getAccountType(), group, true);
        BigDecimal openingBalance = request.getOpeningBalance();
        if ((group == AccountGroup.MONEY && openingBalance.signum() < 0)
                || (group == AccountGroup.CUSTOM && openingBalance.signum() != 0)) {
            throw invalidField(ErrorCode.INVALID_OPENING_BALANCE, "openingBalance", "Invalid opening balance for account group");
        }
        User user = lockUser(userId);
        String name = request.getName().strip();
        String key = nameKey(name);
        if (accounts.existsByUserIdAndAccountGroupAndNameKey(userId, group, key)) {
            throw duplicateName();
        }
        Instant now = Instant.now();
        Account account = new Account();
        account.setUser(user);
        account.setName(name);
        account.setNameKey(key);
        account.setAccountGroup(group);
        account.setAccountType(type);
        account.setOpeningBalance(openingBalance.setScale(2, RoundingMode.UNNECESSARY));
        account.setDescription(request.getDescription());
        account.setStatus(AccountStatus.ACTIVE);
        account.setCreatedAt(now);
        account.setUpdatedAt(now);
        return response(accounts.saveAndFlush(account));
    }

    @Transactional(readOnly = true)
    public AccountPage list(Long userId, String groupValue, String typeValue, String statusValue,
                            String search, Pageable pageable) {
        AccountGroup group = parseGroup(groupValue, false);
        AccountType type = parseType(typeValue, group, false);
        AccountStatus status = parseStatus(statusValue);
        Specification<Account> specification = (root, query, builder) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(builder.equal(root.get("user").get("id"), userId));
            if (group != null) {
                predicates.add(builder.equal(root.get("accountGroup"), group));
            }
            if (type != null) {
                predicates.add(builder.equal(root.get("accountType"), type));
            }
            if (status != null) {
                predicates.add(builder.equal(root.get("status"), status));
            }
            if (search != null && !search.isBlank()) {
                String escaped = search.strip().toLowerCase(Locale.ROOT).replace("\\", "\\\\")
                        .replace("%", "\\%").replace("_", "\\_");
                predicates.add(builder.like(builder.lower(root.get("name")), "%" + escaped + "%", '\\'));
            }
            return builder.and(predicates.toArray(Predicate[]::new));
        };
        Page<Account> page = accounts.findAll(specification, pageable);
        return new AccountPage(page.getContent().stream().map(this::response).toList(), page.getNumber(),
                page.getSize(), page.getTotalElements(), page.getTotalPages());
    }

    @Transactional(readOnly = true)
    public AccountResponse get(Long userId, Long accountId) {
        return response(find(userId, accountId));
    }

    @Transactional
    public AccountResponse update(Long userId, Long accountId, UpdateAccount request) {
        lockUser(userId);
        Account account = findForUpdate(userId, accountId);
        String name = request.getName().strip();
        String key = nameKey(name);
        if (accounts.existsByUserIdAndAccountGroupAndNameKeyAndIdNot(userId, account.getAccountGroup(), key, accountId)) {
            throw duplicateName();
        }
        account.setName(name);
        account.setNameKey(key);
        account.setDescription(request.getDescription());
        account.setUpdatedAt(Instant.now());
        return response(account);
    }

    @Transactional
    public AccountResponse changeStatus(Long userId, Long accountId, AccountStatus target) {
        Account account = findForUpdate(userId, accountId);
        if (account.getStatus() == target) {
            if (target == AccountStatus.ARCHIVED) {
                throw error(HttpStatus.CONFLICT, ErrorCode.ACCOUNT_ALREADY_ARCHIVED, "Account is already archived");
            }
            throw error(HttpStatus.CONFLICT, ErrorCode.ACCOUNT_ALREADY_ACTIVE, "Account is already active");
        }
        account.setStatus(target);
        account.setUpdatedAt(Instant.now());
        return response(account);
    }

    @Transactional(readOnly = true)
    public BalanceResponse balance(Long userId, Long accountId) {
        Account account = find(userId, accountId);
        return new BalanceResponse(account.getId(), account.getAccountGroup(),
            balances.balance(userId, account));
    }

    @Transactional(readOnly = true)
    public StatementResponse statement(Long userId, Long accountId) {
        Account account = find(userId, accountId);
        List<AccountEntry> accountEntries = entries.findByUserIdAndAccountIdOrderByIdAsc(userId, accountId);
        BigDecimal entryTotal = accountEntries.stream().map(AccountEntry::getSignedAmount)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal balance = balances.balance(account.getOpeningBalance(), entryTotal);
        List<StatementEntry> statement = accountEntries.stream().map(entry -> new StatementEntry(entry.getId(),
            entry.getTransaction().getId(), entry.getRevision(), entry.getEntryKind(),
            entry.getSignedAmount(), entry.getCreatedAt())).toList();
        return new StatementResponse(account.getId(), account.getAccountGroup(), account.getOpeningBalance(),
            balance, statement);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Account lockActiveFinancialAccount(Long userId, Long accountId) {
        Account account = findForUpdate(userId, accountId);
        requireActive(account);
        if (account.getAccountGroup() == AccountGroup.CUSTOM) {
            throw invalidField(ErrorCode.INVALID_ACCOUNT_GROUP, "accountGroup", "Tracking-only accounts cannot be used for financial transactions");
        }
        return account;
    }

    private Account find(Long userId, Long accountId) {
        return accounts.findByIdAndUserId(accountId, userId).orElseThrow(this::notFound);
    }

    private Account findForUpdate(Long userId, Long accountId) {
        return accounts.findLockedByIdAndUserId(accountId, userId).orElseThrow(this::notFound);
    }

    private void requireActive(Account account) {
        if (account.getStatus() != AccountStatus.ACTIVE) {
            throw error(HttpStatus.CONFLICT, ErrorCode.ACCOUNT_ARCHIVED, "Account is archived");
        }
    }

    private User lockUser(Long userId) {
        return users.findByIdForUpdate(userId).orElseThrow(() ->
                error(HttpStatus.FORBIDDEN, ErrorCode.ACCOUNT_ACCESS_DENIED, "Access denied"));
    }

    private AccountGroup parseGroup(String value, boolean required) {
        if (value == null && !required) {
            return null;
        }
        try {
            return AccountGroup.valueOf(value);
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw invalidField(ErrorCode.INVALID_ACCOUNT_GROUP, "accountGroup", "Invalid account group");
        }
    }

    private AccountType parseType(String value, AccountGroup group, boolean creating) {
        if (value == null && (!creating || group != AccountGroup.MONEY)) {
            return null;
        }
        if (group != null && group != AccountGroup.MONEY) {
            throw invalidField(ErrorCode.INVALID_ACCOUNT_TYPE, "accountType", "Account type is only allowed for money accounts");
        }
        try {
            return AccountType.valueOf(value);
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw invalidField(ErrorCode.INVALID_ACCOUNT_TYPE, "accountType", "Invalid account type");
        }
    }

    private AccountStatus parseStatus(String value) {
        if (value == null) {
            return null;
        }
        try {
            return AccountStatus.valueOf(value);
        } catch (IllegalArgumentException exception) {
            throw error(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "Invalid account status");
        }
    }

    private String nameKey(String name) {
        String normalized = Normalizer.normalize(name, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(normalized.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    private AccountResponse response(Account account) {
        return new AccountResponse(account.getId(), account.getName(), account.getAccountGroup(),
                account.getAccountType(), account.getOpeningBalance(), account.getDescription(),
                account.getStatus(), account.getCreatedAt(), account.getUpdatedAt());
    }

    private ApiException notFound() {
        return error(HttpStatus.NOT_FOUND, ErrorCode.ACCOUNT_NOT_FOUND, "Account not found");
    }

    private ApiException duplicateName() {
        return error(HttpStatus.CONFLICT, ErrorCode.ACCOUNT_NAME_ALREADY_EXISTS, "Account name already exists in this group");
    }

    private ApiException error(HttpStatus status, ErrorCode code, String message) {
        return new ApiException(status, code, message);
    }

    private ApiException invalidField(ErrorCode code, String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message, Map.of(field, message));
    }
}