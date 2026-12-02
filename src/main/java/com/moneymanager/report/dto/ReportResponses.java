package com.moneymanager.report.dto;

import com.moneymanager.account.entity.AccountGroup;
import com.moneymanager.repayment.dto.RepaymentResponses.OutstandingResponse;
import com.moneymanager.transaction.entity.TransactionType;
import com.moneymanager.transaction.entity.EntryKind;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public final class ReportResponses {
    private ReportResponses() {
    }

    public record MonthlySummaryReport(int year, int month, BigDecimal totalIncome,
                                       BigDecimal totalExpenses, BigDecimal netIncome,
                                       long transactionCount) {}

    public record CategorySummaryItem(Long categoryId, String categoryName, BigDecimal totalAmount,
                                      long transactionCount, BigDecimal percentage) {}

    public record CategorySummaryReport(String type, LocalDate fromDate, LocalDate toDate,
                                        BigDecimal totalAmount, List<CategorySummaryItem> categories) {}

    public record AccountStatementItem(Long entryId, Long transactionId, TransactionType transactionType,
                                       LocalDate transactionDate, Instant createdAt, String description,
                                       BigDecimal signedMovement, BigDecimal debit, BigDecimal credit,
                                       String personMovement, BigDecimal runningBalance, EntryKind entryKind,
                                       int revision) {}

    public record AccountStatementPage(List<AccountStatementItem> items, int page, int size,
                                       long totalElements, int totalPages) {}

    public record AccountStatementReport(Long accountId, String accountName, AccountGroup accountGroup,
                                         LocalDate fromDate, LocalDate toDate, BigDecimal openingBalance,
                                         BigDecimal closingBalance, AccountStatementPage transactions) {}

    public record LendingBorrowingReport(BigDecimal totalLent, BigDecimal totalBorrowed,
                                        BigDecimal totalReceivedThroughRepayments,
                                        BigDecimal totalRepaid, BigDecimal currentReceivable,
                                        BigDecimal currentPayable, OutstandingPage outstanding,
                                        BigDecimal directPersonalReceivable, BigDecimal directPersonalPayable,
                                        BigDecimal combinedReceivable, BigDecimal combinedPayable) {}

    public record OutstandingPage(List<OutstandingResponse> items, int page, int size,
                                  long totalElements, int totalPages) {}
}
