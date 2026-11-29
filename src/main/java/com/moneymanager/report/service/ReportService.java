package com.moneymanager.report.service;

import com.moneymanager.account.entity.Account;
import com.moneymanager.account.entity.AccountGroup;
import com.moneymanager.account.repository.AccountRepository;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.repayment.dto.RepaymentResponses.OutstandingResponse;
import com.moneymanager.repayment.service.RepaymentService;
import com.moneymanager.repayment.service.RepaymentService.LoanTotals;
import com.moneymanager.report.dto.ReportResponses.*;
import com.moneymanager.transaction.entity.AccountEntry;
import com.moneymanager.transaction.entity.TransactionType;
import com.moneymanager.transaction.repository.AccountEntryRepository;
import com.moneymanager.transaction.repository.FinancialTransactionRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReportService {
    private final FinancialTransactionRepository transactions;
    private final AccountEntryRepository entries;
    private final AccountRepository accounts;
    private final RepaymentService repayments;

    public ReportService(FinancialTransactionRepository transactions, AccountEntryRepository entries,
                         AccountRepository accounts, RepaymentService repayments) {
        this.transactions = transactions;
        this.entries = entries;
        this.accounts = accounts;
        this.repayments = repayments;
    }

    @Transactional(readOnly = true)
    public MonthlySummaryReport monthly(Long userId, int year, int month) {
        LocalDate from = LocalDate.of(year, month, 1);
        LocalDate to = from.withDayOfMonth(from.lengthOfMonth());
        BigDecimal income = BigDecimal.ZERO;
        BigDecimal expenses = BigDecimal.ZERO;
        long incomeCount = 0;
        long expenseCount = 0;
        List<Object[]> incomeRows = transactions.reportMonthlyTotals(userId, TransactionType.INCOME, from, to);
        if (!incomeRows.isEmpty()) {
            income = (BigDecimal) incomeRows.getFirst()[0];
            incomeCount = ((Number) incomeRows.getFirst()[1]).longValue();
        }
        List<Object[]> expenseRows = transactions.reportMonthlyTotals(userId, TransactionType.EXPENSE, from, to);
        if (!expenseRows.isEmpty()) {
            expenses = (BigDecimal) expenseRows.getFirst()[0];
            expenseCount = ((Number) expenseRows.getFirst()[1]).longValue();
        }
        return new MonthlySummaryReport(year, month, income, expenses, income.subtract(expenses), incomeCount + expenseCount);
    }

    @Transactional(readOnly = true)
    public CategorySummaryReport category(Long userId, String typeValue, LocalDate from, LocalDate to) {
        validateRange(from, to);
        TransactionType type;
        try {
            type = TransactionType.valueOf(typeValue);
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw invalidReportType();
        }
        if (type != TransactionType.EXPENSE && type != TransactionType.INCOME) {
            throw invalidReportType();
        }
        List<CategorySummaryItem> items = new ArrayList<>();
        List<Object[]> rows = transactions.categoryTotals(userId, type, from, to);
        BigDecimal total = BigDecimal.ZERO;
        for (Object[] row : rows) {
            BigDecimal amount = (BigDecimal) row[2];
            total = total.add(amount);
        }
        for (Object[] row : rows) {
            Long categoryId = (Long) row[0];
            String categoryName = (String) row[1];
            BigDecimal amount = (BigDecimal) row[2];
            long count = ((Number) row[3]).longValue();
            BigDecimal percentage = total.signum() == 0 ? BigDecimal.ZERO
                    : amount.multiply(BigDecimal.valueOf(100)).divide(total, 2, RoundingMode.HALF_UP);
            items.add(new CategorySummaryItem(categoryId, categoryName, amount, count, percentage));
        }
        return new CategorySummaryReport(type.name(), from, to, total, items);
    }

    @Transactional(readOnly = true)
    public AccountStatementReport accountStatement(Long userId, Long accountId, LocalDate from,
                                                   LocalDate to, int page, int size) {
        validateRange(from, to);
        if (page < 0 || size < 1 || size > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "Invalid report pagination");
        }
        Account account = accounts.findByIdAndUserId(accountId, userId).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, ErrorCode.ACCOUNT_NOT_FOUND, "Account not found"));
        Pageable pageable = PageRequest.of(page, size);
        Page<AccountEntry> statement = entries.statementEntries(userId, accountId, from, to, pageable);
        BigDecimal opening = account.getOpeningBalance().add(entries.sumBeforeDate(userId, accountId, from));
        BigDecimal closing = opening.add(entries.sumForPeriod(userId, accountId, from, to));
        BigDecimal running = opening;
        if (!statement.getContent().isEmpty() && statement.getNumber() > 0) {
            AccountEntry first = statement.getContent().getFirst();
            running = running.add(entries.sumBeforeStatementEntry(userId, accountId, from, to,
                    first.getTransaction().getTransactionDate(), first.getTransaction().getCreatedAt(), first.getId()));
        }
        List<AccountStatementItem> items = new ArrayList<>();
        for (AccountEntry entry : statement.getContent()) {
            BigDecimal movement = entry.getSignedAmount();
            running = running.add(movement);
            BigDecimal debit = movement.signum() < 0 ? movement.negate() : BigDecimal.ZERO;
            BigDecimal credit = movement.signum() > 0 ? movement : BigDecimal.ZERO;
            String personMovement = null;
            if (account.getAccountGroup() == AccountGroup.PERSON) {
                personMovement = movement.signum() > 0 ? "RECEIVABLE" : movement.signum() < 0 ? "PAYABLE" : "NONE";
            }
            items.add(new AccountStatementItem(entry.getId(), entry.getTransaction().getId(),
                    entry.getTransaction().getType(), entry.getTransaction().getTransactionDate(),
                    entry.getCreatedAt(), entry.getTransaction().getDescription(), movement, debit, credit,
                    personMovement, running));
        }
        AccountStatementPage transactions = new AccountStatementPage(items, statement.getNumber(), statement.getSize(),
                statement.getTotalElements(), statement.getTotalPages());
        return new AccountStatementReport(account.getId(), account.getName(), account.getAccountGroup(),
                from, to, opening, closing, transactions);
    }

    @Transactional(readOnly = true)
    public LendingBorrowingReport lendingBorrowing(Long userId, String type, Long personId,
                                                   String status, LocalDate dueDate, Boolean overdue,
                                                   int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "Invalid report pagination");
        }
        LoanTotals totals = repayments.loanTotals(userId);
        Pageable pageable = PageRequest.of(page, size);
        com.moneymanager.repayment.dto.RepaymentResponses.OutstandingPage outstanding = repayments.outstanding(userId, type, personId, status,
                dueDate, overdue, pageable);
        List<OutstandingResponse> items = outstanding.items();
        OutstandingPage reportPage = new OutstandingPage(items, outstanding.page(), outstanding.size(),
                outstanding.totalElements(), outstanding.totalPages());
        return new LendingBorrowingReport(totals.lent(), totals.borrowed(), totals.received(), totals.repaid(),
                totals.receivable(), totals.payable(), reportPage);
    }

    private void validateRange(LocalDate from, LocalDate to) {
        if (from == null || to == null || from.isAfter(to)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_DATE_RANGE, "Invalid report date range");
        }
    }

    private ApiException invalidReportType() {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_REPORT_TYPE, "Invalid report type");
    }
}
