package com.moneymanager.dashboard.service;

import com.moneymanager.account.entity.AccountGroup;
import com.moneymanager.account.service.LedgerBalanceService;
import com.moneymanager.account.service.LedgerBalanceService.AccountBalance;
import com.moneymanager.dashboard.dto.DashboardResponses.*;
import com.moneymanager.personal.service.PersonalOperationReader;
import com.moneymanager.personal.service.PersonalOperationReader.Classification;
import com.moneymanager.personal.service.PersonalDebtService;
import com.moneymanager.personal.service.PersonalDebtService.DirectTotals;
import com.moneymanager.repayment.service.RepaymentService;
import com.moneymanager.repayment.service.RepaymentService.LoanTotals;
import com.moneymanager.transaction.entity.TransactionType;
import com.moneymanager.transaction.repository.FinancialTransactionRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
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
    private final PersonalOperationReader personalOperations;
    private final PersonalDebtService personalDebts;

    public DashboardService(LedgerBalanceService balances, FinancialTransactionRepository transactions,
                            RepaymentService repayments, Clock dashboardClock,
                            PersonalOperationReader personalOperations, PersonalDebtService personalDebts) {
        this.personalOperations = personalOperations;
        this.personalDebts = personalDebts;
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
        List<RecentTransaction> rows = transactions.recentForDashboard(userId, PageRequest.of(0, 10));
        List<Long> operationIds = rows.stream().filter(row -> row.type() == TransactionType.ON_BEHALF)
                .map(RecentTransaction::id).toList();
        List<Long> paymentIds = rows.stream().filter(row -> row.type() == TransactionType.DEBT_PAYMENT)
                .map(RecentTransaction::id).toList();
        if (operationIds.isEmpty() && paymentIds.isEmpty()) return rows;
        Map<Long, Classification> views = personalOperations.classify(userId, operationIds, paymentIds);
        return rows.stream().map(row -> {
            Classification view = views.get(row.id());
            return view == null ? row : row.withOperation(view.operationId(), view.ownExpenseAmount(), view.components());
        }).toList();
    }

    @Transactional(readOnly = true)
    public MonthlySummary monthly(Long userId, YearMonth period) {
        BigDecimal income = BigDecimal.ZERO;
        BigDecimal expenses = BigDecimal.ZERO;
        List<Object[]> totals = transactions.dashboardMonthlyTotals(userId, period.atDay(1), period.atEndOfMonth());
        if (!totals.isEmpty()) {
            Object[] row = totals.getFirst();
            if (row[0] != null) income = (BigDecimal) row[0];
            if (row[1] != null) expenses = (BigDecimal) row[1];
            if (row[2] != null) expenses = expenses.add((BigDecimal) row[2]);
            if (row[3] != null) expenses = expenses.add((BigDecimal) row[3]);
        }
        return new MonthlySummary(period.getYear(), period.getMonthValue(), income, expenses);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Outstanding outstanding(Long userId) {
        LoanTotals totals = repayments.loanTotals(userId);
        DirectTotals direct = personalDebts.directTotals(userId);
        return new Outstanding(totals.lent(), totals.borrowed(), totals.received(), totals.repaid(),
                totals.receivable(), totals.payable(), direct.receivable(), direct.payable(),
                totals.receivable().add(direct.receivable()), totals.payable().add(direct.payable()));
    }
}