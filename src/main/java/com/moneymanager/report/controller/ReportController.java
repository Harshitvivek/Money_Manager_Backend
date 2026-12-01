package com.moneymanager.report.controller;

import com.moneymanager.common.dto.ApiErrorResponse;
import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.report.dto.ReportResponses.*;
import com.moneymanager.report.service.ReportService;
import com.moneymanager.transaction.service.FinancialContractGuard;
import java.time.LocalDate;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/reports")
public class ReportController {
    private static final Logger log = LoggerFactory.getLogger(ReportController.class);
    private final ReportService reports;
    private final FinancialContractGuard contractGuard;

    public ReportController(ReportService reports, FinancialContractGuard contractGuard) {
        this.reports = reports;
        this.contractGuard = contractGuard;
    }

    @GetMapping("/monthly-summary")
    public ApiResponse<MonthlySummaryReport> monthly(@AuthenticationPrincipal Long userId,
                                                     @RequestParam String year,
                                                     @RequestParam String month) {
        int reportYear = parseYear(year);
        int reportMonth = parseMonth(month);
        return ApiResponse.success(reports.monthly(requireUserId(userId), reportYear, reportMonth));
    }

    @GetMapping("/category-summary")
    public ApiResponse<CategorySummaryReport> category(@AuthenticationPrincipal Long userId,
                                                        @RequestParam String type,
                                                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
                                                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate) {
        validateRange(fromDate, toDate);
        return ApiResponse.success(reports.category(requireUserId(userId), type, fromDate, toDate));
    }

    @GetMapping("/account-statement")
    public ApiResponse<AccountStatementReport> accountStatement(@AuthenticationPrincipal Long userId,
                                                                 @RequestParam Long accountId,
                                                                 @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
                                                                 @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
                                                                 @RequestParam(defaultValue = "0") int page,
                                                                 @RequestParam(defaultValue = "20") int size,
                                                                 @RequestHeader(value = FinancialContractGuard.HEADER, required = false) String contract) {
        validateRange(fromDate, toDate);
        Long owner = requireUserId(userId);
        contractGuard.requireReadable(owner, contract);
        AccountStatementReport report = reports.accountStatement(owner, accountId, fromDate, toDate, page, size);
        contractGuard.requireReadable(contract, report.transactions().items().stream().map(AccountStatementItem::transactionType).toList());
        return ApiResponse.success(report);
    }

    @GetMapping("/lending-borrowing")
    public ApiResponse<LendingBorrowingReport> lendingBorrowing(@AuthenticationPrincipal Long userId,
                                                                  @RequestParam(required = false) Long personId,
                                                                  @RequestParam(required = false) String type,
                                                                  @RequestParam(required = false) String status,
                                                                  @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dueDate,
                                                                  @RequestParam(required = false) Boolean overdue,
                                                                  @RequestParam(defaultValue = "0") int page,
                                                                  @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(reports.lendingBorrowing(requireUserId(userId), type, personId,
                status, dueDate, overdue, page, size));
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ApiErrorResponse> generationFailed(DataAccessException exception) {
        com.moneymanager.common.exception.ExceptionDiagnostics.logFailure(log, "Unable to generate report", exception);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ApiErrorResponse.of(
                "Report generation failed", ErrorCode.REPORT_GENERATION_FAILED.name(), null));
    }

    private int parseYear(String value) {
        try {
            if (!value.matches("[0-9]{1,4}")) throw new NumberFormatException();
            int year = Integer.parseInt(value);
            if (year < 1 || year > 9999) throw new NumberFormatException();
            return year;
        } catch (NumberFormatException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_YEAR, "Invalid year", Map.of("year", "Invalid year"));
        }
    }

    private int parseMonth(String value) {
        try {
            if (!value.matches("[0-9]{1,2}")) throw new NumberFormatException();
            int month = Integer.parseInt(value);
            if (month < 1 || month > 12) throw new NumberFormatException();
            return month;
        } catch (NumberFormatException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_MONTH, "Invalid month", Map.of("month", "Invalid month"));
        }
    }

    private void validateRange(LocalDate from, LocalDate to) {
        if (from == null || to == null || from.isAfter(to)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_DATE_RANGE,
                    "Invalid report date range", Map.of("dateRange", "Invalid report date range"));
        }
    }

    private Long requireUserId(Long userId) {
        if (userId == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.REPORT_ACCESS_DENIED, "Access denied");
        }
        return userId;
    }
}
