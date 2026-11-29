package com.moneymanager.dashboard.service;

import com.moneymanager.account.entity.AccountGroup;
import com.moneymanager.account.service.LedgerBalanceService;
import com.moneymanager.account.service.LedgerBalanceService.AccountBalance;
import com.moneymanager.dashboard.dto.DashboardResponses.*;
import com.moneymanager.repayment.service.RepaymentService;
import com.moneymanager.repayment.service.RepaymentService.LoanTotals;
import com.moneymanager.transaction.entity.TransactionType;
import com.moneymanager.transaction.repository.FinancialTransactionRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.YearMonth;
import java.util.List;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DashboardService {
    private final LedgerBalanceService balances;
    private final FinancialTransactionRepository transactions;
    private final RepaymentService repayments;
    private final Clock clock;

    public DashboardService(LedgerBalanceService balances, FinancialTransactionRepository transactions,
                            RepaymentService repayments, Clock dashboardClock) {
        this.balances = balances;
        this.transactions = transactions;
        this.repayments = repayments;
        this.clock = dashboardClock;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Summary summary(Long userId) {
        List<AccountBalance> accounts = balances.financialAccountBalances(userId);
        BigDecimal money = BigDecimal.ZERO;
        BigDecimal receivable = BigDecimal.ZERO;
        BigDecimal payable = BigDecimal.ZERO;
        for (AccountBalance account : accounts) {
            if (account.accountGroup() == AccountGroup.MONEY) {
                money = money.add(account.balance());
            } else if (account.balance().signum() > 0) {
                receivable = receivable.add(account.balance());
            } else if (account.balance().signum() < 0) {
                payable = payable.add(account.balance().negate());
            }
        }
        YearMonth current = YearMonth.now(clock);
        MonthlySummary period = monthly(userId, current);
        return new Summary(money, receivable, payable, money.add(receivable).subtract(payable),
                period.income(), period.expenses(), current.getYear(), current.getMonthValue());
    }

    @Transactional(readOnly = true)
    public Accounts accounts(Long userId) {
        List<AccountBalance> accountBalances = balances.financialAccountBalances(userId);
        return new Accounts(accountBalances.stream().filter(account -> account.accountGroup() == AccountGroup.MONEY).toList(),
                accountBalances.stream().filter(account -> account.accountGroup() == AccountGroup.PERSON).toList());
    }

    @Transactional(readOnly = true)
    public List<RecentTransaction> recent(Long userId) {
        return transactions.recentForDashboard(userId, PageRequest.of(0, 10));
    }

    @Transactional(readOnly = true)
    public MonthlySummary monthly(Long userId, YearMonth period) {
        BigDecimal income = BigDecimal.ZERO;
        BigDecimal expenses = BigDecimal.ZERO;
        for (Object[] row : transactions.monthlyTotals(userId, period.atDay(1), period.atEndOfMonth())) {
            if (row[0] == TransactionType.INCOME) income = (BigDecimal) row[1];
            if (row[0] == TransactionType.EXPENSE) expenses = (BigDecimal) row[1];
        }
        return new MonthlySummary(period.getYear(), period.getMonthValue(), income, expenses);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Outstanding outstanding(Long userId) {
        LoanTotals totals = repayments.loanTotals(userId);
        return new Outstanding(totals.lent(), totals.borrowed(), totals.received(), totals.repaid(),
                totals.receivable(), totals.payable());
    }
}