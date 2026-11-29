package com.moneymanager.account.dto;

import com.moneymanager.account.entity.AccountGroup;
import com.moneymanager.account.entity.AccountStatus;
import com.moneymanager.account.entity.AccountType;
import java.math.BigDecimal;

public record AccountLedgerTotal(Long id, String name, AccountGroup accountGroup, AccountType accountType,
                                 AccountStatus status, BigDecimal openingBalance, BigDecimal entryTotal) {
}