package com.moneymanager.dashboard.dto;

import com.moneymanager.account.service.LedgerBalanceService.AccountBalance;
import com.moneymanager.transaction.entity.TransactionStatus;
import com.moneymanager.transaction.entity.TransactionType;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public final class DashboardResponses {
    private DashboardResponses() {
    }

    public record Summary(BigDecimal totalAvailableMoney, BigDecimal totalReceivable, BigDecimal totalPayable,
                          BigDecimal netFinancialPosition, BigDecimal currentPeriodIncome,
                          BigDecimal currentPeriodExpenses, int year, int month) {}
    public record Accounts(List<AccountBalance> moneyAccounts, List<AccountBalance> personAccounts) {}
    public record RecentTransaction(Long id, TransactionType type, BigDecimal amount, LocalDate transactionDate,
                                    Instant createdAt, TransactionStatus status, String accountName,
                                    String sourceAccountName, String destinationAccountName, String personName,
                                    String categoryName, String description) {}
    public record MonthlySummary(int year, int month, BigDecimal income, BigDecimal expenses) {}
    public record Outstanding(BigDecimal totalMoneyLent, BigDecimal totalMoneyBorrowed,
                              BigDecimal totalReceivedThroughRepayments, BigDecimal totalAmountRepaid,
                              BigDecimal currentReceivable, BigDecimal currentPayable) {}
}