package com.moneymanager.account.dto;

import com.moneymanager.account.entity.AccountGroup;
import com.moneymanager.account.entity.AccountStatus;
import com.moneymanager.account.entity.AccountType;
import com.moneymanager.transaction.entity.EntryKind;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public final class AccountResponses {
    private AccountResponses() {
    }

    public record AccountResponse(Long id, String name, AccountGroup accountGroup, AccountType accountType,
                                  BigDecimal openingBalance, String description, AccountStatus status,
                                  Instant createdAt, Instant updatedAt) {}
    public record AccountPage(List<AccountResponse> items, int page, int size, long totalElements, int totalPages) {}
    public record BalanceResponse(Long accountId, AccountGroup accountGroup, BigDecimal balance) {}
    public record StatementEntry(Long entryId, Long transactionId, int revision, EntryKind entryKind,
                                 BigDecimal signedAmount, Instant createdAt) {}
    public record StatementResponse(Long accountId, AccountGroup accountGroup, BigDecimal openingBalance,
                                    BigDecimal balance, List<StatementEntry> transactions) {}
}