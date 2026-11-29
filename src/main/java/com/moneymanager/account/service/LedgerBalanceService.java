package com.moneymanager.account.service;

import com.moneymanager.account.entity.Account;
import com.moneymanager.account.entity.AccountGroup;
import com.moneymanager.account.entity.AccountStatus;
import com.moneymanager.account.entity.AccountType;
import com.moneymanager.transaction.repository.AccountEntryRepository;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class LedgerBalanceService {
    private final AccountEntryRepository entries;

    public LedgerBalanceService(AccountEntryRepository entries) {
        this.entries = entries;
    }

    public record AccountBalance(Long id, String name, AccountGroup accountGroup, AccountType accountType,
                                 AccountStatus status, BigDecimal balance) {}

    public BigDecimal balance(Long userId, Account account) {
        return balance(account.getOpeningBalance(), entries.sumForAccount(userId, account.getId()));
    }

    public BigDecimal balance(BigDecimal openingBalance, BigDecimal entryTotal) {
        return openingBalance.add(entryTotal);
    }

    public List<AccountBalance> financialAccountBalances(Long userId) {
        return entries.totalsForFinancialAccounts(userId).stream().map(total -> new AccountBalance(
                total.id(), total.name(), total.accountGroup(), total.accountType(), total.status(),
                balance(total.openingBalance(), total.entryTotal()))).toList();
    }
}