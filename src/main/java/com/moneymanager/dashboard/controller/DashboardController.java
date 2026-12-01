package com.moneymanager.dashboard.controller;

import com.moneymanager.common.dto.ApiErrorResponse;
import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.dashboard.dto.DashboardResponses.*;
import com.moneymanager.dashboard.service.DashboardService;
import com.moneymanager.group.dto.GroupReportDtos.DashboardActivityPage;
import com.moneymanager.group.service.GroupReportService;
import com.moneymanager.transaction.service.FinancialContractGuard;
import java.time.Clock;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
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
@RequestMapping("/api/v1/dashboard")
public class DashboardController {
    private static final Logger log = LoggerFactory.getLogger(DashboardController.class);
    private final DashboardService dashboard;
    private final Clock clock;
    private final FinancialContractGuard contractGuard;
    private final GroupReportService groupReports;

    public DashboardController(DashboardService dashboard, Clock dashboardClock, FinancialContractGuard contractGuard,
                              GroupReportService groupReports) {
        this.dashboard = dashboard;
        this.clock = dashboardClock;
        this.contractGuard = contractGuard;
        this.groupReports = groupReports;
    }

    @GetMapping("/summary")
    public ApiResponse<Summary> summary(@AuthenticationPrincipal Long userId) {
        return ApiResponse.success(dashboard.summary(requireUserId(userId)));
    }

    @GetMapping("/accounts")
    public ApiResponse<Accounts> accounts(@AuthenticationPrincipal Long userId) {
        return ApiResponse.success(dashboard.accounts(requireUserId(userId)));
    }

    @GetMapping("/recent-transactions")
    public ApiResponse<List<RecentTransaction>> recent(@AuthenticationPrincipal Long userId,
            @RequestHeader(value = FinancialContractGuard.HEADER, required = false) String contract) {
        Long owner = requireUserId(userId);
        // Fixed ten-row view: gating on returned rows avoids an extra query while never exposing ON_BEHALF rows to old clients.
        List<RecentTransaction> rows = dashboard.recent(owner);
        contractGuard.requireReadable(contract, rows.stream().map(RecentTransaction::type).toList());
        return ApiResponse.success(rows);
    }

    @GetMapping("/monthly-summary")
    public ApiResponse<MonthlySummary> monthly(@AuthenticationPrincipal Long userId,
                                                @RequestParam(required = false) String year,
                                                @RequestParam(required = false) String month) {
        YearMonth current = YearMonth.now(clock);
        int selectedYear = parseNumber(year, current.getYear(), 1, 9999, ErrorCode.INVALID_YEAR, "year");
        int selectedMonth = parseNumber(month, current.getMonthValue(), 1, 12, ErrorCode.INVALID_MONTH, "month");
        return ApiResponse.success(dashboard.monthly(requireUserId(userId), YearMonth.of(selectedYear, selectedMonth)));
    }

    @GetMapping("/outstanding")
    public ApiResponse<Outstanding> outstanding(@AuthenticationPrincipal Long userId) {
        return ApiResponse.success(dashboard.outstanding(requireUserId(userId)));
    }

    @GetMapping("/group-activity")
    public ApiResponse<DashboardActivityPage> groupActivity(@AuthenticationPrincipal Long userId,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.success(groupReports.dashboardActivity(requireUserId(userId), page(page, size)));
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ApiErrorResponse> dataUnavailable(DataAccessException exception) {
        com.moneymanager.common.exception.ExceptionDiagnostics.logFailure(log, "Unable to load dashboard data", exception);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ApiErrorResponse.of(
                "Dashboard data unavailable", ErrorCode.DASHBOARD_DATA_UNAVAILABLE.name(), null));
    }

    private int parseNumber(String value, int defaultValue, int minimum, int maximum, ErrorCode code, String field) {
        if (value == null) return defaultValue;
        try {
            if (!value.matches("[0-9]{1,4}")) throw new NumberFormatException();
            int parsed = Integer.parseInt(value);
            if (parsed < minimum || parsed > maximum) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, code, "Invalid " + field, Map.of(field, "Invalid " + field));
        }
    }

    private Long requireUserId(Long userId) {
        if (userId == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.DASHBOARD_ACCESS_DENIED, "Access denied");
        }
        return userId;
    }

    private org.springframework.data.domain.Pageable page(Integer page, Integer size) {
        int selectedPage = page == null ? 0 : page;
        int selectedSize = size == null ? 10 : size;
        if (selectedPage < 0 || selectedSize < 1 || selectedSize > 50)
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "Invalid dashboard pagination");
        return org.springframework.data.domain.PageRequest.of(selectedPage, selectedSize);
    }
}