package com.moneymanager.group.dto;

import com.moneymanager.group.dto.GroupDtos.PageResponse;
import com.moneymanager.group.dto.GroupDtos.PersonRef;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Response contracts for shared group expenses, positions and balances. Amounts are exact JSON numbers. */
public final class GroupExpenseDtos {
    private GroupExpenseDtos() {}

    /** Minimal immutable acknowledgment of a group financial write; rich data is fetched under current permissions. */
    public record GroupWriteAck(Long operationId, String resourceType, Long resourceId, long revision, Long receiptId) {}

    public record MemberRef(Long membershipId, String username, String displayName) {}

    public record CategoryRef(Long id, String name) {}

    /** {@code percentage} is null except for PERCENT splits and is always null in a PERSONAL_SLICE view. */
    public record AllocationResponse(Long membershipId, PersonRef member, BigDecimal amount, BigDecimal percentage) {}

    /**
     * {@code visibility} is FULL or PERSONAL_SLICE. A personal slice (former non-author participant) has null
     * {@code amount}/{@code splitMethod} and contains only the caller's own allocation. {@code expenseKind} is SHARED or
     * BUSINESS; a BUSINESS expense has null {@code splitMethod}, no allocations and a {@code businessClaim}.
     */
    public record GroupExpenseResponse(Long id, Long groupId, long revision, String status, String visibility,
                                       Long authorMembershipId, MemberRef author, BigDecimal amount,
                                       LocalDate transactionDate, String description, CategoryRef groupCategory,
                                       String splitMethod, List<AllocationResponse> allocations, Instant createdAt,
                                       Instant updatedAt, String expenseKind, BusinessClaim businessClaim) {}

    /** List item; {@code myShare} is the caller's current allocation or null when the caller is not a participant. */
    public record GroupExpenseSummary(Long id, Long groupId, long revision, String status, String visibility,
                                      Long authorMembershipId, MemberRef author, BigDecimal amount,
                                      LocalDate transactionDate, String description, CategoryRef groupCategory,
                                      String splitMethod, Integer participantCount, BigDecimal myShare,
                                      Instant createdAt, Instant updatedAt, String expenseKind,
                                      BusinessClaim businessClaim) {}

    /**
     * The obligation a business expense records: {@code business} owes the claimant (always the author) the full
     * {@code amount}. No colleague shares the cost and nothing awaits approval.
     */
    public record BusinessClaim(PositionParty business, Long claimantMembershipId, MemberRef claimant,
                                BigDecimal amount) {}

    public record PreviewAllocation(Long membershipId, PersonRef member, BigDecimal amount, BigDecimal percentage,
                                    BigDecimal baseAmount, boolean remainderAwarded) {}

    public record Rounding(String unit, String rule, int remainderPaise, String explanation) {}

    public record Obligation(MemberRef debtor, MemberRef creditor, BigDecimal amount) {}

    /**
     * Authoritative, non-binding preview: nothing is stored, reserved or authorized by it. For a BUSINESS expense
     * {@code splitMethod}, {@code payerShare} and {@code rounding} are null, {@code allocations}/{@code obligations}
     * are empty and {@code businessClaim} describes the single business-to-claimant obligation.
     */
    public record ExpensePreview(Long groupId, long groupRevision, String currency, BigDecimal amount,
                                 LocalDate transactionDate, String description, CategoryRef groupCategory,
                                 String splitMethod, MemberRef payer, BigDecimal payerShare,
                                 List<PreviewAllocation> allocations, Rounding rounding,
                                 List<Obligation> obligations, String expenseKind, BusinessClaim businessClaim) {}

    /**
     * {@code kind} is MEMBER (membership/username/displayName set) or BUSINESS (groupId, businessEntityId and the
     * group's current name as {@code name}; member fields null). The business is never a member or personal account.
     */
    public record PositionParty(String kind, Long membershipId, String username, String displayName, Long groupId,
                                Long businessEntityId, String name) {}

    /**
     * Zero positions have null {@code debtor}/{@code creditor} and amount 0.00. SHARED_PAIR parties are ordered by
     * membership ID; BUSINESS_CLAIM parties are [business, employee].
     */
    public record PositionResponse(Long positionId, String kind, long revision, List<PositionParty> parties,
                                   PositionParty debtor, PositionParty creditor, BigDecimal amount) {}

    /**
     * Lifetime figures cover current revisions of posted expenses; {@code netOutstanding} is the sum of the member's
     * position events (positive means the group owes the member). In a shared group the nets over all members sum to
     * zero. In a business group {@code lifetimePaid} is the member's total claimed, {@code lifetimeShare} is null and
     * the member nets are offset by the business entity (see {@link BusinessBalance}).
     */
    public record MemberBalance(Long membershipId, PersonRef member, String status, BigDecimal lifetimePaid,
                                BigDecimal lifetimeShare, BigDecimal netOutstanding) {}

    /**
     * The business entity's side of a business group. {@code netOutstanding} uses the member sign convention (negative
     * means the business owes), so it plus every member net is zero. {@code totalLiability} is what the business owes
     * employees across claims; {@code totalReceivable} what employees owe the business.
     */
    public record BusinessBalance(PositionParty business, BigDecimal netOutstanding, BigDecimal totalLiability,
                                  BigDecimal totalReceivable, boolean offsetsMemberBalances) {}

    /**
     * Group totals are null in a PERSONAL_SLICE view (former members see only their own row). {@code business} is
     * present only in the FULL view of a BUSINESS_EXPENSES group.
     */
    public record BalancesResponse(Long groupId, String currency, String visibility, BigDecimal totalExpense,
                                   Long expenseCount, PageResponse<MemberBalance> members, String groupType,
                                   BusinessBalance business) {}

    /**
     * One version of an expense. In a PERSONAL_SLICE view {@code amount}/{@code splitMethod} are null, allocations
     * contain only the caller's own row (empty when they were not part of that version) and percentages are null.
     * {@code businessClaim} is set only for BUSINESS expenses seen in full.
     */
    public record ExpenseVersion(long revision, String status, BigDecimal amount, LocalDate transactionDate,
                                 String description, CategoryRef groupCategory, String splitMethod,
                                 List<AllocationResponse> allocations, BusinessClaim businessClaim) {}

    /**
     * One appended obligation event (or, in a preview, one event that would be appended): {@code debtor} owes
     * {@code creditor} {@code amount} more. {@code eventType} is EXPENSE_SHARE/BUSINESS_CLAIM for a creation and
     * SHARE_ADJUSTMENT/CLAIM_ADJUSTMENT for a correction or reversal, whose direction may be the reverse of the
     * original obligation. {@code eventId} is null in a preview; {@code positionId} is null for a pair not yet created.
     */
    public record ObligationChange(Long eventId, String eventType, Long positionId, PositionParty debtor,
                                   PositionParty creditor, BigDecimal amount) {}

    /** Directed balance; a zero balance has null parties and amount 0.00. */
    public record Balance(PositionParty debtor, PositionParty creditor, BigDecimal amount) {}

    /** Current outstanding of one affected position before and after the previewed change (all expenses included). */
    public record PositionEffect(Long positionId, String kind, List<PositionParty> parties, Balance before,
                                 Balance after) {}

    /**
     * Authoritative, non-binding before/after preview of a correction ({@code changeKind} CORRECTED) or reversal
     * (REVERSED, {@code after} and {@code rounding} null). Only the active author can request it; nothing is stored,
     * locked or reserved.
     */
    public record ExpenseChangePreview(Long groupId, long groupRevision, String currency, Long expenseId,
                                       long expectedRevision, String changeKind, String expenseKind,
                                       ExpenseVersion before, ExpenseVersion after, Rounding rounding,
                                       List<ObligationChange> adjustments, List<PositionEffect> positions) {}

    /**
     * One immutable revision with its actor, reason (null for CREATED) and the obligation events it appended. In a
     * PERSONAL_SLICE view only events with the caller as a party are included.
     */
    public record ExpenseRevisionResponse(Long id, long revision, String changeKind, String status,
                                          String visibility, Long actorMembershipId, MemberRef actor, String reason,
                                          Instant createdAt, ExpenseVersion version,
                                          List<ObligationChange> obligationChanges) {}
}
