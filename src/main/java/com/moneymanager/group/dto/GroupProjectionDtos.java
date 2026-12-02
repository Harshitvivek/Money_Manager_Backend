package com.moneymanager.group.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public final class GroupProjectionDtos {
    private GroupProjectionDtos() {}

    public record PendingItem(String kind, Long sourceId, long sourceRevision, String status, String privateError) {}
    public record ProjectionItem(String sourceKind, Long sourceId, Long groupId, Long acceptedSourceRevision,
                                 Long latestSourceRevision, Long projectionRevision, String state,
                                 List<Long> transactionIds, List<PendingItem> pendingItems,
                                 @JsonInclude(JsonInclude.Include.NON_NULL) String groupName,
                                 @JsonInclude(JsonInclude.Include.NON_NULL) String sourceLabel) {}
    public record ProjectionPage(List<ProjectionItem> items, int page, int size, long totalElements, int totalPages) {}
    public record SettlementSource(Long groupId, Long settlementId) {}
    public record ProjectionPreview(String sourceKind, Long sourceId, long sourceRevision, String mode,
                                    BigDecimal expenseAmount, BigDecimal moneyChange,
                                    List<PrivateEffect> privateEffects, List<String> notices) {}
    public record DraftProjectionPreview(long groupRevision, BigDecimal expenseAmount, BigDecimal moneyChange,
                                         List<PrivateEffect> privateEffects, List<String> notices) {}
    public record PrivateEffect(Long accountId, BigDecimal change) {}
    public record ProjectionAck(Long operationId, String resourceType, Long resourceId, long revision, Long receiptId) {}
    public record ProjectionRequest(Long expectedSourceRevision, Long expectedProjectionRevision, String mode,
                                    Long expenseCategoryId, Long moneyAccountId, List<PartyMapping> partyMappings,
                                    Long expectedReceiptRevision) {}
    public record PartyMapping(String partyKind, Long membershipId, Long personAccountId) {}
}
