package com.moneymanager.common.controller;

import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.group.service.GroupAccess;
import com.moneymanager.group.service.GroupExpenseService;
import com.moneymanager.group.service.GroupSettlementService;
import com.moneymanager.group.service.GroupProjectionService;
import com.moneymanager.group.service.GroupReportService;
import com.moneymanager.personal.service.PersonalOperationService;
import com.moneymanager.transaction.service.FinancialContractGuard;
import com.moneymanager.user.service.GroupIdentityService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/capabilities")
public class CapabilitiesController {
    private final PersonalOperationService personalOperations;
    private final GroupIdentityService groupIdentity;
    private final GroupAccess groupAccess;
    private final GroupExpenseService groupExpenses;
    private final GroupSettlementService groupSettlements;
    private final GroupProjectionService groupProjections;
    private final GroupReportService groupReports;

    public CapabilitiesController(PersonalOperationService personalOperations, GroupIdentityService groupIdentity,
                                  GroupAccess groupAccess, GroupExpenseService groupExpenses,
                                  GroupSettlementService groupSettlements, GroupProjectionService groupProjections,
                                  GroupReportService groupReports) {
        this.personalOperations = personalOperations;
        this.groupIdentity = groupIdentity;
        this.groupAccess = groupAccess;
        this.groupExpenses = groupExpenses;
        this.groupSettlements = groupSettlements;
        this.groupProjections = groupProjections;
        this.groupReports = groupReports;
    }

    /**
     * {@code groupMembership} requires both the identity and membership flags.
     * {@code groupFinancials} is true only when every group finance gate is open: shared expenses, business expenses
     * and settlements (the full group money loop).
     * {@code groupSharedExpenses} reports the shared-expense posting gate (plus membership and identity).
     * {@code groupBusinessExpenses} reports the business-claim posting gate (plus membership and identity).
     * {@code groupSettlements} reports the settlement/compensation write gate (plus membership and identity).
     */
    public record Capabilities(int financialContract, boolean personalExpenseOperations, boolean personalDebtPayments,
                               boolean personalOperationPreview, boolean groupIdentity, boolean groupFinancials,
                               boolean groupMembership, boolean groupSharedExpenses, boolean groupBusinessExpenses,
                               boolean groupSettlements, boolean groupPersonalProjection,
                               boolean groupReports) {}

    @GetMapping
    public ApiResponse<Capabilities> get() {
        boolean financials = groupSettlements.enabled() && groupExpenses.enabled() && groupExpenses.businessEnabled();
        return ApiResponse.success(new Capabilities(Integer.parseInt(FinancialContractGuard.CURRENT_VERSION),
                personalOperations.enabled(), true, true, groupIdentity.enabled(), financials,
                groupAccess.enabled(), groupExpenses.enabled(), groupExpenses.businessEnabled(),
                groupSettlements.enabled(), groupProjections.enabled(), groupReports.enabled()));
    }
}
