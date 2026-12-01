package com.moneymanager.group.controller;

import static com.moneymanager.group.controller.GroupRequests.page;
import static com.moneymanager.group.controller.GroupRequests.user;

import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.group.dto.GroupReportDtos.CategoryReport;
import com.moneymanager.group.dto.GroupReportDtos.Summary;
import com.moneymanager.group.service.GroupReportService;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/groups/{groupId}/reports")
public class GroupReportController {
    private final GroupReportService reports;

    public GroupReportController(GroupReportService reports) {
        this.reports = reports;
    }

    @GetMapping("/summary")
    public ApiResponse<Summary> summary(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
            @RequestParam(required = false) Long memberMembershipId,
            @RequestParam(required = false) Long groupCategoryId,
            @RequestParam(required = false) String status) {
        return ApiResponse.success(reports.summary(user(userId), groupId, fromDate, toDate, memberMembershipId,
                groupCategoryId, status));
    }

    @GetMapping("/categories")
    public ApiResponse<CategoryReport> categories(@AuthenticationPrincipal Long userId, @PathVariable Long groupId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
            @RequestParam(required = false) Long memberMembershipId,
            @RequestParam(required = false) Long groupCategoryId,
            @RequestParam(required = false) String status) {
        return ApiResponse.success(reports.categories(user(userId), groupId, fromDate, toDate, memberMembershipId,
                groupCategoryId, status));
    }
}
