package com.moneymanager.group.dto;

import com.moneymanager.group.dto.GroupDtos.PageResponse;
import com.moneymanager.group.dto.GroupDtos.PersonRef;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public final class GroupReportDtos {
    private GroupReportDtos() {}

    public record MemberTotals(Long membershipId, PersonRef member, BigDecimal paid, BigDecimal allocatedShare) {}

    public record Summary(Long groupId, String groupType, String currency, String visibility,
                         LocalDate fromDate, LocalDate toDate, String expenseDateBasis,
                         String correctionDateBasis, String settlementDateBasis,
                         BigDecimal totalExpense, Long expenseCount, BigDecimal totalPaid,
                         BigDecimal totalAllocatedShare, BigDecimal confirmedSettlementAmount,
                         BigDecimal confirmedCompensationAmount, BusinessSummary business,
                         List<MemberTotals> members) {}

    public record BusinessSummary(BigDecimal businessSpend, BigDecimal claimantPaid,
                                  BigDecimal reimbursements, BigDecimal compensationCredits,
                                  BigDecimal netReimbursed) {}

    public record Category(Long groupCategoryId, String categoryName, BigDecimal totalExpense, long expenseCount) {}

    public record CategoryReport(Long groupId, String currency, String visibility, LocalDate fromDate,
                                 LocalDate toDate, BigDecimal totalExpense, List<Category> categories) {}

    public record DashboardActivity(Long id, Long groupId, String groupName, String groupType,
                                   String visibility, String status, LocalDate transactionDate,
                                   BigDecimal amount, String description, Instant recordedAt) {}

    public record DashboardActivityPage(PageResponse<DashboardActivity> activity) {}
}
