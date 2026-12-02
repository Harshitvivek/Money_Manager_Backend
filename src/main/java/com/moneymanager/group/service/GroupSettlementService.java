package com.moneymanager.group.service;

import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.group.dto.GroupDtos.PageResponse;
import com.moneymanager.group.dto.GroupDtos.PersonRef;
import com.moneymanager.group.dto.GroupExpenseDtos.GroupWriteAck;
import com.moneymanager.group.dto.GroupExpenseDtos.PositionParty;
import com.moneymanager.group.dto.GroupSettlementDtos.Compensation;
import com.moneymanager.group.dto.GroupSettlementDtos.CompensationHead;
import com.moneymanager.group.dto.GroupSettlementDtos.Proposer;
import com.moneymanager.group.dto.GroupSettlementDtos.Receipt;
import com.moneymanager.group.dto.GroupSettlementDtos.ReceiptAllocation;
import com.moneymanager.group.dto.GroupSettlementDtos.Settlement;
import com.moneymanager.group.dto.GroupSettlementDtos.SettlementSummary;
import com.moneymanager.group.dto.GroupSettlementDtos.Transition;
import com.moneymanager.group.dto.StrictBody;
import com.moneymanager.group.entity.ExpenseGroup;
import com.moneymanager.group.entity.GroupFinancialEvent;
import com.moneymanager.group.entity.GroupMembership;
import com.moneymanager.group.entity.GroupPosition;
import com.moneymanager.group.entity.GroupReceiptCompensationHead;
import com.moneymanager.group.entity.GroupSettlement;
import com.moneymanager.group.entity.GroupSettlementCompensation;
import com.moneymanager.group.entity.GroupSettlementReceipt;
import com.moneymanager.group.entity.GroupSettlementReceiptAllocation;
import com.moneymanager.group.entity.GroupSettlementTransition;
import com.moneymanager.group.repository.GroupFinancialEventRepository;
import com.moneymanager.group.repository.GroupMembershipRepository;
import com.moneymanager.group.repository.GroupPositionRepository;
import com.moneymanager.group.repository.GroupReceiptCompensationHeadRepository;
import com.moneymanager.group.repository.GroupSettlementCompensationRepository;
import com.moneymanager.group.repository.GroupSettlementReceiptAllocationRepository;
import com.moneymanager.group.repository.GroupSettlementReceiptRepository;
import com.moneymanager.group.repository.GroupSettlementRepository;
import com.moneymanager.group.repository.GroupSettlementTransitionRepository;
import com.moneymanager.group.service.GroupAccess.Access;
import com.moneymanager.group.service.GroupAccess.Locked;
import com.moneymanager.transaction.service.FinancialIdempotencyStore;
import com.moneymanager.transaction.service.FinancialIdempotencyStore.StoredResponse;
import com.moneymanager.user.entity.User;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * Counterpart-confirmed group settlements (Chunk 14). They record payments made outside the app; nothing here moves
 * real money or touches a personal ledger.
 *
 * <p>A proposal changes no balance and reserves nothing. Only the counterpart may confirm or reject it, and only the
 * proposer may cancel it. Confirmation locks and revalidates state, revision, position revision, authority, direction
 * and outstanding amount, then appends exactly one SETTLEMENT event, one immutable receipt with oldest-first lot
 * allocations and a compensation head; other pending proposals on that position are invalidated. Shared: the debtor or
 * the creditor proposes for their exact pair. Business: the employee, or an active owner/admin other than that
 * employee acting for the business, proposes; the other side confirms. Former members keep access to their own
 * historical obligations and an archived group still allows settlement.
 *
 * <p>A compensation undoes part of a confirmed receipt after the counterpart confirms it: it appends one COMPENSATION
 * event (the original debt direction) and advances the receipt's compensation head, capped at the uncompensated
 * amount. Receipts and confirmed compensations are never edited or deleted.
 *
 * <p>Lock order (spec section 9): actor user, idempotency replay, group row, memberships ascending, the position, then
 * settlement rows, compensation rows, receipt/compensation-head rows, each ascending. Every settlement and expense
 * write holds the group row first, so writes on one group are serialized.
 */
@Service
public class GroupSettlementService implements PendingSettlementProposalInvalidator {
    public static final String PROPOSE_OPERATION = "GROUP_SETTLEMENT_PROPOSE";
    public static final String CONFIRM_OPERATION = "GROUP_SETTLEMENT_CONFIRM";
    public static final String REJECT_OPERATION = "GROUP_SETTLEMENT_REJECT";
    public static final String CANCEL_OPERATION = "GROUP_SETTLEMENT_CANCEL";
    public static final String COMPENSATION_PROPOSE_OPERATION = "SETTLEMENT_COMPENSATION_PROPOSE";
    public static final String COMPENSATION_CONFIRM_OPERATION = "SETTLEMENT_COMPENSATION_CONFIRM";
    public static final String COMPENSATION_REJECT_OPERATION = "SETTLEMENT_COMPENSATION_REJECT";
    public static final String COMPENSATION_CANCEL_OPERATION = "SETTLEMENT_COMPENSATION_CANCEL";
    static final String SETTLEMENT_RESOURCE = "GROUP_SETTLEMENT";
    static final String COMPENSATION_RESOURCE = "SETTLEMENT_COMPENSATION";
    private static final Set<String> STATES = Set.of(GroupSettlement.PENDING, GroupSettlement.CONFIRMED,
            GroupSettlement.REJECTED, GroupSettlement.CANCELLED, GroupSettlement.INVALIDATED);
    private static final BigDecimal ZERO = new BigDecimal("0.00");

    enum Action { CONFIRM, REJECT, CANCEL }

    private final boolean settlementsEnabled;
    private final GroupAccess access;
    private final GroupViews views;
    private final GroupMembershipRepository memberships;
    private final GroupPositionRepository positions;
    private final GroupFinancialEventRepository events;
    private final GroupSettlementRepository settlements;
    private final GroupSettlementCompensationRepository compensations;
    private final GroupSettlementReceiptRepository receipts;
    private final GroupReceiptCompensationHeadRepository heads;
    private final GroupSettlementReceiptAllocationRepository allocations;
    private final GroupSettlementTransitionRepository transitions;
    private final FinancialIdempotencyStore idempotency;
    private final ObjectProvider<GroupProjectionService> projections;

    public GroupSettlementService(@Value("${app.features.group-settlements:false}") boolean settlementsEnabled,
                                  GroupAccess access, GroupViews views, GroupMembershipRepository memberships,
                                  GroupPositionRepository positions, GroupFinancialEventRepository events,
                                  GroupSettlementRepository settlements,
                                  GroupSettlementCompensationRepository compensations,
                                  GroupSettlementReceiptRepository receipts,
                                  GroupReceiptCompensationHeadRepository heads,
                                  GroupSettlementReceiptAllocationRepository allocations,
                                  GroupSettlementTransitionRepository transitions,
                                  FinancialIdempotencyStore idempotency,
                                  ObjectProvider<GroupProjectionService> projections) {
        this.settlementsEnabled = settlementsEnabled;
        this.access = access;
        this.views = views;
        this.memberships = memberships;
        this.positions = positions;
        this.events = events;
        this.settlements = settlements;
        this.compensations = compensations;
        this.receipts = receipts;
        this.heads = heads;
        this.allocations = allocations;
        this.transitions = transitions;
        this.idempotency = idempotency;
        this.projections = projections;
    }

    /** Settlement writes need their own gate plus the membership and identity gates; reads are never gated. */
    public boolean enabled() {
        return settlementsEnabled && access.enabled();
    }

    private void requireEnabled() {
        if (!enabled())
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.FEATURE_DISABLED, "Group settlements are not enabled");
    }

    // ---------------------------------------------------------------- settlement writes

    /** Proposes a settlement of the caller's own pair/claim. Returns {@code 201} with a {@code GroupWriteAck}. */
    public StoredResponse propose(Long userId, Long groupId, String key, JsonNode json) {
        if (!enabled() && !idempotency.hasRecord(userId, key)) requireEnabled();
        FinancialIdempotencyStore.validateKey(key);
        ProposalDraft draft = parseProposal(json);
        String fingerprint = idempotency.fingerprint(new ProposalPayload("group.settlement.propose.v1", groupId,
                draft.positionId(), draft.expectedPositionRevision(), draft.debtorMembershipId(),
                draft.creditorMembershipId(), draft.employeeMembershipId(), draft.direction(),
                draft.amount().toPlainString(), draft.transactionDate().toString(), draft.description()));
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of());
            var replay = idempotency.replay(userId, key, PROPOSE_OPERATION, fingerprint);
            if (replay.isPresent()) return replay.get();
            requireEnabled();
            GroupMembership mineRead = memberships.findByGroupIdAndUserId(groupId, userId)
                    .orElseThrow(GroupAccess::groupNotFound);
            GroupPosition positionRead = positions.findByIdAndGroupId(draft.positionId(), groupId)
                    .orElseThrow(GroupSettlementService::positionNotFound);
            Locked locked = access.lockGroup(actor, groupId, Stream.of(mineRead.getId(),
                    positionRead.getLowerMembershipId(), positionRead.getHigherMembershipId(),
                    positionRead.getEmployeeMembershipId()).filter(Objects::nonNull).toList());
            GroupMembership me = locked.membership(mineRead.getId());
            ExpenseGroup group = locked.group();
            GroupPosition position = positions.lockByIdAndGroup(draft.positionId(), groupId)
                    .orElseThrow(GroupSettlementService::positionNotFound);
            Parties parties = proposalParties(group, position, draft);
            String represented = proposerRole(me, parties, group);
            if (position.getRevision() != draft.expectedPositionRevision()) throw positionStale();
            BigDecimal owed = owed(position, parties);
            if (draft.amount().compareTo(owed) > 0) throw exceedsBalance(owed);

            Instant now = GroupViews.now();
            GroupSettlement settlement = new GroupSettlement();
            settlement.setGroupId(groupId);
            settlement.setPositionId(position.getId());
            settlement.setRevision(0);
            settlement.setState(GroupSettlement.PENDING);
            settlement.setPositionRevision(position.getRevision());
            settlement.setBusinessEntityId(parties.businessEntityId());
            settlement.setDirection(parties.direction());
            settlement.setDebtorMembershipId(parties.debtor());
            settlement.setCreditorMembershipId(parties.creditor());
            settlement.setProposerMembershipId(me.getId());
            settlement.setRepresentedParty(represented);
            settlement.setAmount(draft.amount());
            settlement.setTransactionDate(draft.transactionDate());
            settlement.setDescription(draft.description());
            settlement.setCreatedAt(now);
            settlement.setUpdatedAt(now);
            settlements.saveAndFlush(settlement);
            GroupSettlementTransition transition = transition(groupId, settlement.getId(), null, null,
                    GroupSettlement.PENDING, 0, me.getId(), null, now);
            return idempotency.record(actor, key, PROPOSE_OPERATION, fingerprint, HttpStatus.CREATED.value(),
                    ApiResponse.success(new GroupWriteAck(transition.getId(), SETTLEMENT_RESOURCE, settlement.getId(),
                            0, null)), now);
        });
    }

    public StoredResponse confirm(Long userId, Long groupId, Long settlementId, String key, JsonNode json) {
        return transitionSettlement(userId, groupId, settlementId, key, json, Action.CONFIRM);
    }

    public StoredResponse reject(Long userId, Long groupId, Long settlementId, String key, JsonNode json) {
        return transitionSettlement(userId, groupId, settlementId, key, json, Action.REJECT);
    }

    public StoredResponse cancel(Long userId, Long groupId, Long settlementId, String key, JsonNode json) {
        return transitionSettlement(userId, groupId, settlementId, key, json, Action.CANCEL);
    }

    private StoredResponse transitionSettlement(Long userId, Long groupId, Long settlementId, String key,
                                                JsonNode json, Action action) {
        if (!enabled() && !idempotency.hasRecord(userId, key)) requireEnabled();
        FinancialIdempotencyStore.validateKey(key);
        StrictBody body = StrictBody.of(json, "expectedRevision", "expectedPositionRevision");
        Long expectedRevision = body.revision("expectedRevision");
        Long expectedPositionRevision = body.revision("expectedPositionRevision");
        body.throwIfInvalid();
        String operation = switch (action) {
            case CONFIRM -> CONFIRM_OPERATION;
            case REJECT -> REJECT_OPERATION;
            case CANCEL -> CANCEL_OPERATION;
        };
        String fingerprint = idempotency.fingerprint(new TransitionPayload("group.settlement."
                + action.name().toLowerCase() + ".v1", groupId, settlementId, expectedRevision,
                expectedPositionRevision));
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of());
            var replay = idempotency.replay(userId, key, operation, fingerprint);
            if (replay.isPresent()) return replay.get();
            requireEnabled();
            GroupMembership mineRead = memberships.findByGroupIdAndUserId(groupId, userId)
                    .orElseThrow(GroupAccess::groupNotFound);
            GroupSettlement read = settlements.findByIdAndGroupId(settlementId, groupId)
                    .orElseThrow(GroupSettlementService::settlementNotFound);
            Locked locked = access.lockGroup(actor, groupId, Stream.of(mineRead.getId(), read.getDebtorMembershipId(),
                    read.getCreditorMembershipId(), read.getProposerMembershipId()).filter(Objects::nonNull).toList());
            GroupMembership me = locked.membership(mineRead.getId());
            if (!visible(me, read)) throw settlementNotFound();
            GroupPosition position = positions.lockByIdAndGroup(read.getPositionId(), groupId)
                    .orElseThrow(GroupSettlementService::positionNotFound);
            GroupSettlement settlement = settlements.lockByGroupAndIds(groupId, List.of(settlementId)).get(0);
            if (!settlement.isPending()) throw stateInvalid(settlement.getState());
            GroupAccess.requireRevision(settlement.getRevision(), expectedRevision, "settlement proposal");
            if (position.getRevision() != expectedPositionRevision
                    || settlement.getPositionRevision() != position.getRevision()) throw positionStale();
            Parties parties = Parties.of(settlement);
            requireResponder(me, settlement.getProposerMembershipId(), settlement.getRepresentedParty(), parties,
                    action, locked);

            Instant now = GroupViews.now();
            Long receiptId = null;
            String target = switch (action) {
                case CONFIRM -> GroupSettlement.CONFIRMED;
                case REJECT -> GroupSettlement.REJECTED;
                case CANCEL -> GroupSettlement.CANCELLED;
            };
            if (action == Action.CONFIRM) {
                BigDecimal owed = owed(position, parties);
                if (settlement.getAmount().compareTo(owed) > 0) throw exceedsBalance(owed);
                GroupSettlementReceipt receipt = appendReceipt(settlement, position, me, now);
                receiptId = receipt.getId();
                GroupProjectionService projectionService = projections.getIfAvailable();
                if (projectionService != null) projectionService.recordSettlement(receipt);
            }
            settlement.setState(target);
            settlement.setRevision(settlement.getRevision() + 1);
            settlement.setRespondedByMembershipId(me.getId());
            settlement.setRespondedAt(now);
            settlement.setUpdatedAt(now);
            settlements.saveAndFlush(settlement);
            GroupSettlementTransition transition = transition(groupId, settlement.getId(), null,
                    GroupSettlement.PENDING, target, settlement.getRevision(), me.getId(), null, now);
            if (action == Action.CONFIRM)
                invalidateSettlements(List.of(position.getId()), settlement.getId(),
                        GroupSettlement.SETTLEMENT_CONFIRMED, now);
            return idempotency.record(actor, key, operation, fingerprint, HttpStatus.OK.value(),
                    ApiResponse.success(new GroupWriteAck(transition.getId(), SETTLEMENT_RESOURCE, settlement.getId(),
                            settlement.getRevision(), receiptId)), now);
        });
    }

    /**
     * Appends the confirmed settlement exactly once: the receipt, the position revision, one SETTLEMENT event (the
     * receiver now "owes" the payer the amount, offsetting the debt), its oldest-first allocations and a zero head.
     */
    private GroupSettlementReceipt appendReceipt(GroupSettlement settlement, GroupPosition position,
                                                 GroupMembership confirmer, Instant now) {
        List<GroupFinancialEvent> history = events.findByPositionIdOrderByIdAsc(position.getId());
        List<Lot> open = openLots(position, history);
        int debtDirection = Parties.of(settlement).debtDirection(position);

        advance(position, now);
        GroupSettlementReceipt receipt = new GroupSettlementReceipt();
        receipt.setGroupId(settlement.getGroupId());
        receipt.setPositionId(position.getId());
        receipt.setSettlementId(settlement.getId());
        receipt.setBusinessEntityId(settlement.getBusinessEntityId());
        receipt.setDirection(settlement.getDirection());
        receipt.setDebtorMembershipId(settlement.getDebtorMembershipId());
        receipt.setCreditorMembershipId(settlement.getCreditorMembershipId());
        receipt.setAmount(settlement.getAmount());
        receipt.setTransactionDate(settlement.getTransactionDate());
        receipt.setPositionRevision(position.getRevision());
        receipt.setConfirmedByMembershipId(confirmer.getId());
        receipt.setConfirmedAt(now);
        receipts.saveAndFlush(receipt);

        GroupFinancialEvent event = event(position, GroupFinancialEvent.SETTLEMENT, settlement.getBusinessEntityId(),
                settlement.getCreditorMembershipId(), settlement.getDebtorMembershipId(), settlement.getAmount(), now);
        event.setSettlementReceiptId(receipt.getId());
        events.saveAndFlush(event);

        allocations.saveAllAndFlush(allocate(receipt.getId(), open, debtDirection, settlement.getAmount()));

        GroupReceiptCompensationHead head = new GroupReceiptCompensationHead();
        head.setReceiptId(receipt.getId());
        head.setGroupId(settlement.getGroupId());
        head.setRevision(0);
        head.setCompensatedAmount(ZERO);
        head.setUpdatedAt(now);
        heads.saveAndFlush(head);
        return receipt;
    }

    // ---------------------------------------------------------------- compensation writes

    /** Proposes undoing part of a confirmed receipt. Returns {@code 201} with a {@code GroupWriteAck}. */
    public StoredResponse proposeCompensation(Long userId, Long groupId, Long settlementId, String key,
                                              JsonNode json) {
        if (!enabled() && !idempotency.hasRecord(userId, key)) requireEnabled();
        FinancialIdempotencyStore.validateKey(key);
        StrictBody body = StrictBody.of(json, "expectedReceiptRevision", "amount", "transactionDate", "reason");
        Long expectedReceiptRevision = body.revision("expectedReceiptRevision");
        BigDecimal rawAmount = body.decimal("amount", true);
        LocalDate date = date(body);
        String reason = reason(body);
        body.throwIfInvalid();
        BigDecimal amount = GroupSplit.amount("amount", rawAmount, false);
        String fingerprint = idempotency.fingerprint(new CompensationPayload("group.settlement-compensation.propose.v1",
                groupId, settlementId, expectedReceiptRevision, amount.toPlainString(), date.toString(), reason));
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of());
            var replay = idempotency.replay(userId, key, COMPENSATION_PROPOSE_OPERATION, fingerprint);
            if (replay.isPresent()) return replay.get();
            requireEnabled();
            GroupMembership mineRead = memberships.findByGroupIdAndUserId(groupId, userId)
                    .orElseThrow(GroupAccess::groupNotFound);
            GroupSettlement settlement = settlements.findByIdAndGroupId(settlementId, groupId)
                    .orElseThrow(GroupSettlementService::settlementNotFound);
            Locked locked = access.lockGroup(actor, groupId, Stream.of(mineRead.getId(),
                    settlement.getDebtorMembershipId(), settlement.getCreditorMembershipId())
                    .filter(Objects::nonNull).toList());
            GroupMembership me = locked.membership(mineRead.getId());
            if (!visible(me, settlement)) throw settlementNotFound();
            GroupSettlementReceipt receipt = receipts.findBySettlementId(settlementId).orElse(null);
            if (receipt == null)
                throw new ApiException(HttpStatus.CONFLICT, ErrorCode.SETTLEMENT_STATE_INVALID,
                        "Only a confirmed settlement can be compensated");
            Parties parties = Parties.of(settlement);
            String represented = proposerRole(me, parties, locked.group());
            GroupPosition position = positions.lockByIdAndGroup(receipt.getPositionId(), groupId)
                    .orElseThrow(GroupSettlementService::positionNotFound);
            GroupReceiptCompensationHead head = heads.lock(receipt.getId())
                    .orElseThrow(() -> new IllegalStateException("Receipt has no compensation head"));
            GroupAccess.requireRevision(head.getRevision(), expectedReceiptRevision, "receipt compensation head");
            BigDecimal uncompensated = receipt.getAmount().subtract(head.getCompensatedAmount());
            if (amount.compareTo(uncompensated) > 0) throw exceedsReceipt(uncompensated);

            Instant now = GroupViews.now();
            GroupSettlementCompensation compensation = new GroupSettlementCompensation();
            compensation.setGroupId(groupId);
            compensation.setPositionId(position.getId());
            compensation.setOriginalReceiptId(receipt.getId());
            compensation.setReceiptRevision(head.getRevision());
            compensation.setRevision(0);
            compensation.setState(GroupSettlement.PENDING);
            compensation.setPositionRevision(position.getRevision());
            compensation.setBusinessEntityId(receipt.getBusinessEntityId());
            compensation.setDirection(receipt.getDirection());
            compensation.setDebtorMembershipId(receipt.getDebtorMembershipId());
            compensation.setCreditorMembershipId(receipt.getCreditorMembershipId());
            compensation.setProposerMembershipId(me.getId());
            compensation.setRepresentedParty(represented);
            compensation.setAmount(amount);
            compensation.setTransactionDate(date);
            compensation.setReason(reason);
            compensation.setCreatedAt(now);
            compensation.setUpdatedAt(now);
            compensations.saveAndFlush(compensation);
            GroupSettlementTransition transition = transition(groupId, null, compensation.getId(), null,
                    GroupSettlement.PENDING, 0, me.getId(), null, now);
            return idempotency.record(actor, key, COMPENSATION_PROPOSE_OPERATION, fingerprint,
                    HttpStatus.CREATED.value(), ApiResponse.success(new GroupWriteAck(transition.getId(),
                            COMPENSATION_RESOURCE, compensation.getId(), 0, null)), now);
        });
    }

    public StoredResponse confirmCompensation(Long userId, Long groupId, Long compensationId, String key,
                                              JsonNode json) {
        return transitionCompensation(userId, groupId, compensationId, key, json, Action.CONFIRM);
    }

    public StoredResponse rejectCompensation(Long userId, Long groupId, Long compensationId, String key,
                                             JsonNode json) {
        return transitionCompensation(userId, groupId, compensationId, key, json, Action.REJECT);
    }

    public StoredResponse cancelCompensation(Long userId, Long groupId, Long compensationId, String key,
                                             JsonNode json) {
        return transitionCompensation(userId, groupId, compensationId, key, json, Action.CANCEL);
    }

    private StoredResponse transitionCompensation(Long userId, Long groupId, Long compensationId, String key,
                                                  JsonNode json, Action action) {
        if (!enabled() && !idempotency.hasRecord(userId, key)) requireEnabled();
        FinancialIdempotencyStore.validateKey(key);
        StrictBody body = StrictBody.of(json, "expectedRevision", "expectedReceiptRevision");
        Long expectedRevision = body.revision("expectedRevision");
        Long expectedReceiptRevision = body.revision("expectedReceiptRevision");
        body.throwIfInvalid();
        String operation = switch (action) {
            case CONFIRM -> COMPENSATION_CONFIRM_OPERATION;
            case REJECT -> COMPENSATION_REJECT_OPERATION;
            case CANCEL -> COMPENSATION_CANCEL_OPERATION;
        };
        String fingerprint = idempotency.fingerprint(new TransitionPayload("group.settlement-compensation."
                + action.name().toLowerCase() + ".v1", groupId, compensationId, expectedRevision,
                expectedReceiptRevision));
        return access.write(() -> {
            User actor = access.lockUsers(userId, List.of());
            var replay = idempotency.replay(userId, key, operation, fingerprint);
            if (replay.isPresent()) return replay.get();
            requireEnabled();
            GroupMembership mineRead = memberships.findByGroupIdAndUserId(groupId, userId)
                    .orElseThrow(GroupAccess::groupNotFound);
            GroupSettlementCompensation read = compensations.findByIdAndGroupId(compensationId, groupId)
                    .orElseThrow(GroupSettlementService::compensationNotFound);
            Locked locked = access.lockGroup(actor, groupId, Stream.of(mineRead.getId(), read.getDebtorMembershipId(),
                    read.getCreditorMembershipId(), read.getProposerMembershipId()).filter(Objects::nonNull).toList());
            GroupMembership me = locked.membership(mineRead.getId());
            if (!visible(me, read)) throw compensationNotFound();
            GroupPosition position = positions.lockByIdAndGroup(read.getPositionId(), groupId)
                    .orElseThrow(GroupSettlementService::positionNotFound);
            Instant now = GroupViews.now();
            // Settlement rows precede compensation rows in the lock order; confirming changes the position, so the
            // pending settlement proposals on it are locked (and later invalidated) first.
            List<GroupSettlement> pendingSettlements = action == Action.CONFIRM
                    ? settlements.lockPendingOnPositions(List.of(position.getId())) : List.of();
            GroupSettlementCompensation compensation =
                    compensations.lockByGroupAndIds(groupId, List.of(compensationId)).get(0);
            GroupReceiptCompensationHead head = heads.lock(compensation.getOriginalReceiptId())
                    .orElseThrow(() -> new IllegalStateException("Receipt has no compensation head"));
            if (!compensation.isPending()) throw stateInvalid(compensation.getState());
            GroupAccess.requireRevision(compensation.getRevision(), expectedRevision, "compensation proposal");
            if (head.getRevision() != expectedReceiptRevision
                    || compensation.getReceiptRevision() != head.getRevision())
                GroupAccess.requireRevision(head.getRevision(), null, "receipt compensation head");
            Parties parties = Parties.of(compensation);
            requireResponder(me, compensation.getProposerMembershipId(), compensation.getRepresentedParty(), parties,
                    action, locked);

            String target = switch (action) {
                case CONFIRM -> GroupSettlement.CONFIRMED;
                case REJECT -> GroupSettlement.REJECTED;
                case CANCEL -> GroupSettlement.CANCELLED;
            };
            if (action == Action.CONFIRM) {
                GroupSettlementReceipt receipt = receipts.findById(compensation.getOriginalReceiptId())
                        .orElseThrow(() -> new IllegalStateException("Compensation receipt is missing"));
                BigDecimal uncompensated = receipt.getAmount().subtract(head.getCompensatedAmount());
                if (compensation.getAmount().compareTo(uncompensated) > 0) throw exceedsReceipt(uncompensated);
                advance(position, now);
                GroupFinancialEvent event = event(position, GroupFinancialEvent.COMPENSATION,
                        compensation.getBusinessEntityId(), compensation.getDebtorMembershipId(),
                        compensation.getCreditorMembershipId(), compensation.getAmount(), now);
                event.setSettlementCompensationId(compensation.getId());
                events.saveAndFlush(event);
                head.setRevision(head.getRevision() + 1);
                head.setCompensatedAmount(head.getCompensatedAmount().add(compensation.getAmount()));
                head.setUpdatedAt(now);
                heads.saveAndFlush(head);
                compensation.setConfirmedPositionRevision(position.getRevision());
            }
            compensation.setState(target);
            compensation.setRevision(compensation.getRevision() + 1);
            compensation.setRespondedByMembershipId(me.getId());
            compensation.setRespondedAt(now);
            compensation.setUpdatedAt(now);
            compensations.saveAndFlush(compensation);
            if (action == Action.CONFIRM) {
                GroupProjectionService projectionService = projections.getIfAvailable();
                if (projectionService != null) projectionService.recordCompensation(compensation);
            }
            GroupSettlementTransition transition = transition(groupId, null, compensation.getId(),
                    GroupSettlement.PENDING, target, compensation.getRevision(), me.getId(), null, now);
            if (action == Action.CONFIRM) {
                for (GroupSettlement pending : pendingSettlements)
                    invalidate(pending, GroupSettlement.COMPENSATION_CONFIRMED, now);
                for (GroupSettlementCompensation other :
                        compensations.lockPendingForReceipt(compensation.getOriginalReceiptId())) {
                    if (other.getId().equals(compensation.getId())) continue;
                    invalidate(other, now);
                }
            }
            return idempotency.record(actor, key, operation, fingerprint, HttpStatus.OK.value(),
                    ApiResponse.success(new GroupWriteAck(transition.getId(), COMPENSATION_RESOURCE,
                            compensation.getId(), compensation.getRevision(), null)), now);
        });
    }

    // ---------------------------------------------------------------- invalidation hook

    /**
     * Expense revisions that change positions invalidate every PENDING settlement proposal on them (runs in the
     * expense transaction after the positions were locked). Compensation proposals are not affected: their basis is
     * the receipt's compensation head, which an expense change never alters. Confirmed receipts are never touched.
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public int invalidatePendingProposals(PositionInvalidation invalidation) {
        Instant now = GroupViews.now();
        int count = 0;
        for (GroupSettlement pending : settlements.lockPendingOnPositions(invalidation.positionIds())) {
            if (!pending.getGroupId().equals(invalidation.groupId()))
                throw new IllegalStateException("Pending settlement " + pending.getId() + " is not in the group");
            Long current = invalidation.positionRevisions().get(pending.getPositionId());
            if (current == null || pending.getPositionRevision() >= current) continue;
            invalidate(pending, GroupSettlement.EXPENSE_CHANGED, now);
            count++;
        }
        return count;
    }

    private void invalidateSettlements(Collection<Long> positionIds, Long except, String cause, Instant now) {
        for (GroupSettlement pending : settlements.lockPendingOnPositions(positionIds)) {
            if (pending.getId().equals(except)) continue;
            invalidate(pending, cause, now);
        }
    }

    private void invalidate(GroupSettlement settlement, String cause, Instant now) {
        settlement.setState(GroupSettlement.INVALIDATED);
        settlement.setRevision(settlement.getRevision() + 1);
        settlement.setInvalidationCause(cause);
        settlement.setRespondedAt(now);
        settlement.setUpdatedAt(now);
        settlements.saveAndFlush(settlement);
        transition(settlement.getGroupId(), settlement.getId(), null, GroupSettlement.PENDING,
                GroupSettlement.INVALIDATED, settlement.getRevision(), null, cause, now);
    }

    private void invalidate(GroupSettlementCompensation compensation, Instant now) {
        compensation.setState(GroupSettlement.INVALIDATED);
        compensation.setRevision(compensation.getRevision() + 1);
        compensation.setInvalidationCause(GroupSettlement.COMPENSATION_CONFIRMED);
        compensation.setRespondedAt(now);
        compensation.setUpdatedAt(now);
        compensations.saveAndFlush(compensation);
        transition(compensation.getGroupId(), null, compensation.getId(), GroupSettlement.PENDING,
                GroupSettlement.INVALIDATED, compensation.getRevision(), null, GroupSettlement.COMPENSATION_CONFIRMED,
                now);
    }

    // ---------------------------------------------------------------- reads

    /**
     * Caller-visible proposals, newest first. Active members see all of the group's settlements; former members only
     * those where they are a party, the proposer or the responder.
     */
    public PageResponse<SettlementSummary> list(Long userId, Long groupId, String state, Long positionId,
                                                Pageable pageable) {
        if (state != null && !STATES.contains(state))
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST,
                    "state must be PENDING, CONFIRMED, REJECTED, CANCELLED or INVALIDATED");
        return access.read(() -> {
            Access caller = access.access(groupId, userId);
            GroupMembership me = caller.membership();
            Page<GroupSettlement> page = settlements.findVisible(groupId, me.isActive() ? null : me.getId(), state,
                    positionId, pageable);
            List<GroupSettlement> rows = page.getContent();
            Map<Long, GroupSettlementReceipt> receiptOf = receipts.findBySettlementIdIn(
                    rows.stream().map(GroupSettlement::getId).toList()).stream()
                    .collect(Collectors.toMap(GroupSettlementReceipt::getSettlementId, Function.identity()));
            Map<Long, GroupReceiptCompensationHead> headOf = receiptOf.isEmpty() ? Map.of()
                    : heads.findByReceiptIdIn(receiptOf.values().stream().map(GroupSettlementReceipt::getId).toList())
                            .stream().collect(Collectors.toMap(GroupReceiptCompensationHead::getReceiptId,
                                    Function.identity()));
            Map<Long, GroupPosition> positionOf = positions.findAllById(rows.stream()
                    .map(GroupSettlement::getPositionId).distinct().toList()).stream()
                    .collect(Collectors.toMap(GroupPosition::getId, Function.identity()));
            Directory directory = new Directory(caller.group(), rows.stream()
                    .flatMap(s -> Stream.of(s.getDebtorMembershipId(), s.getCreditorMembershipId())).toList());
            List<SettlementSummary> items = rows.stream().map(s -> {
                GroupSettlementReceipt receipt = receiptOf.get(s.getId());
                return new SettlementSummary(s.getId(), groupId, s.getPositionId(),
                        positionOf.get(s.getPositionId()).getKind(), s.getRevision(), s.getPositionRevision(),
                        s.getState(), s.getDirection(),
                        new Proposer(s.getProposerMembershipId(), s.getRepresentedParty()),
                        directory.party(s.getDebtorMembershipId(), s.getBusinessEntityId()),
                        directory.party(s.getCreditorMembershipId(), s.getBusinessEntityId()), s.getAmount(),
                        s.getTransactionDate(), s.getDescription(), s.getRespondedByMembershipId(),
                        s.getRespondedAt(), s.getInvalidationCause(), receipt == null ? null : receipt.getId(),
                        receipt == null ? null : head(receipt, headOf.get(receipt.getId())), s.getCreatedAt(),
                        s.getUpdatedAt());
            }).toList();
            return PageResponse.of(page, items);
        });
    }

    public Settlement get(Long userId, Long groupId, Long settlementId) {
        return access.read(() -> {
            Access caller = access.access(groupId, userId);
            GroupSettlement s = settlements.findByIdAndGroupId(settlementId, groupId)
                    .orElseThrow(GroupSettlementService::settlementNotFound);
            if (!visible(caller.membership(), s)) throw settlementNotFound();
            GroupPosition position = positions.findById(s.getPositionId()).orElseThrow();
            GroupSettlementReceipt receipt = receipts.findBySettlementId(s.getId()).orElse(null);
            List<GroupSettlementCompensation> comps = receipt == null ? List.of()
                    : compensations.findByOriginalReceiptIdOrderByIdAsc(receipt.getId());
            Directory directory = new Directory(caller.group(),
                    List.of(Objects.requireNonNullElse(s.getDebtorMembershipId(), 0L),
                            Objects.requireNonNullElse(s.getCreditorMembershipId(), 0L)));
            return new Settlement(s.getId(), groupId, s.getPositionId(), position.getKind(), s.getRevision(),
                    s.getPositionRevision(), s.getState(), s.getDirection(),
                    new Proposer(s.getProposerMembershipId(), s.getRepresentedParty()),
                    directory.party(s.getDebtorMembershipId(), s.getBusinessEntityId()),
                    directory.party(s.getCreditorMembershipId(), s.getBusinessEntityId()), s.getAmount(),
                    s.getTransactionDate(), s.getDescription(), s.getRespondedByMembershipId(), s.getRespondedAt(),
                    s.getInvalidationCause(), receipt == null ? null : receipt(receipt, directory),
                    receipt == null ? null : head(receipt, heads.findById(receipt.getId()).orElseThrow()),
                    comps.stream().map(c -> compensation(c, s.getId(), directory)).toList(),
                    history(transitions.findBySettlementIdOrderByIdAsc(s.getId())), s.getCreatedAt(),
                    s.getUpdatedAt());
        });
    }

    public Compensation getCompensation(Long userId, Long groupId, Long compensationId) {
        return access.read(() -> {
            Access caller = access.access(groupId, userId);
            GroupSettlementCompensation c = compensations.findByIdAndGroupId(compensationId, groupId)
                    .orElseThrow(GroupSettlementService::compensationNotFound);
            if (!visible(caller.membership(), c)) throw compensationNotFound();
            GroupSettlementReceipt receipt = receipts.findById(c.getOriginalReceiptId()).orElseThrow();
            Directory directory = new Directory(caller.group(),
                    List.of(Objects.requireNonNullElse(c.getDebtorMembershipId(), 0L),
                            Objects.requireNonNullElse(c.getCreditorMembershipId(), 0L)));
            return compensation(c, receipt.getSettlementId(), directory);
        });
    }

    private Receipt receipt(GroupSettlementReceipt r, Directory directory) {
        List<GroupSettlementReceiptAllocation> rows = allocations.findByReceiptIdOrderByLineNumberAsc(r.getId());
        Map<Long, String> typeOf = events.findAllById(rows.stream()
                .map(GroupSettlementReceiptAllocation::getSourceEventId).distinct().toList()).stream()
                .collect(Collectors.toMap(GroupFinancialEvent::getId, GroupFinancialEvent::getEventType));
        List<ReceiptAllocation> items = rows.stream().map(a -> new ReceiptAllocation(a.getLineNumber(),
                a.getAllocationKind(), a.getSourceEventId(), typeOf.get(a.getSourceEventId()), a.getLotEventId(),
                a.getExpenseId(), a.getExpenseRevision(), a.getAmount())).toList();
        return new Receipt(r.getId(), r.getGroupId(), r.getPositionId(), r.getSettlementId(), r.getDirection(),
                directory.party(r.getDebtorMembershipId(), r.getBusinessEntityId()),
                directory.party(r.getCreditorMembershipId(), r.getBusinessEntityId()), r.getAmount(),
                r.getTransactionDate(), r.getPositionRevision(), r.getConfirmedByMembershipId(), r.getConfirmedAt(),
                items);
    }

    private static CompensationHead head(GroupSettlementReceipt receipt, GroupReceiptCompensationHead head) {
        return new CompensationHead(head.getRevision(), head.getCompensatedAmount(),
                receipt.getAmount().subtract(head.getCompensatedAmount()));
    }

    private Compensation compensation(GroupSettlementCompensation c, Long settlementId, Directory directory) {
        return new Compensation(c.getId(), c.getGroupId(), c.getPositionId(), settlementId, c.getOriginalReceiptId(),
                c.getRevision(), c.getReceiptRevision(), c.getPositionRevision(), c.getState(), c.getDirection(),
                new Proposer(c.getProposerMembershipId(), c.getRepresentedParty()),
                directory.party(c.getDebtorMembershipId(), c.getBusinessEntityId()),
                directory.party(c.getCreditorMembershipId(), c.getBusinessEntityId()), c.getAmount(),
                c.getTransactionDate(), c.getReason(), c.getRespondedByMembershipId(), c.getRespondedAt(),
                c.getInvalidationCause(), c.getConfirmedPositionRevision(), c.getCreatedAt(), c.getUpdatedAt(),
                history(transitions.findByCompensationIdOrderByIdAsc(c.getId())));
    }

    private static List<Transition> history(List<GroupSettlementTransition> rows) {
        return rows.stream().map(t -> new Transition(t.getId(), t.getFromState(), t.getToState(), t.getRevision(),
                t.getActorMembershipId(), t.getCause(), t.getCreatedAt())).toList();
    }

    /** Active members see every settlement of the group; a former member only their own (party/proposer/responder). */
    private static boolean visible(GroupMembership viewer, GroupSettlement s) {
        return viewer != null && (viewer.isActive() || involved(viewer.getId(), s.getDebtorMembershipId(),
                s.getCreditorMembershipId(), s.getProposerMembershipId(), s.getRespondedByMembershipId()));
    }

    private static boolean visible(GroupMembership viewer, GroupSettlementCompensation c) {
        return viewer != null && (viewer.isActive() || involved(viewer.getId(), c.getDebtorMembershipId(),
                c.getCreditorMembershipId(), c.getProposerMembershipId(), c.getRespondedByMembershipId()));
    }

    private static boolean involved(Long me, Long... ids) {
        for (Long id : ids) if (me.equals(id)) return true;
        return false;
    }

    // ---------------------------------------------------------------- parties and authority

    /**
     * Paying side and receiving side of a settlement (debtor paid creditor). For a business settlement exactly one of
     * them is null (the business entity) and {@code employee} is the member side.
     */
    record Parties(Long debtor, Long creditor, Long businessEntityId, String direction) {
        static Parties of(GroupSettlement s) {
            return new Parties(s.getDebtorMembershipId(), s.getCreditorMembershipId(), s.getBusinessEntityId(),
                    s.getDirection());
        }

        static Parties of(GroupSettlementCompensation c) {
            return new Parties(c.getDebtorMembershipId(), c.getCreditorMembershipId(), c.getBusinessEntityId(),
                    c.getDirection());
        }

        boolean business() {
            return businessEntityId != null;
        }

        Long employee() {
            return debtor != null ? debtor : creditor;
        }

        /** +1 when the debt that was paid runs first-to-second on the position (see {@link #direction}). */
        int debtDirection(GroupPosition position) {
            return GroupSettlementService.direction(position, debtor);
        }
    }

    /** Validates the requested pair/claim against the position's kind and members. */
    private Parties proposalParties(ExpenseGroup group, GroupPosition position, ProposalDraft draft) {
        boolean claim = GroupPosition.BUSINESS_CLAIM.equals(position.getKind());
        if (claim != GroupExpenseService.isBusiness(group)) throw positionNotFound();
        if (claim) {
            if (draft.employeeMembershipId() == null)
                throw validation("employeeMembershipId", "A business settlement names the employee and a direction");
            if (!draft.employeeMembershipId().equals(position.getEmployeeMembershipId()))
                throw validation("employeeMembershipId", "The employee must be the claim position's employee");
            boolean businessPays = GroupSettlement.BUSINESS_TO_EMPLOYEE.equals(draft.direction());
            Long employee = draft.employeeMembershipId();
            return new Parties(businessPays ? null : employee, businessPays ? employee : null,
                    position.getBusinessEntityId(), draft.direction());
        }
        if (draft.debtorMembershipId() == null)
            throw validation("debtorMembershipId", "A shared settlement names the debtor and the creditor");
        Set<Long> pair = Set.of(position.getLowerMembershipId(), position.getHigherMembershipId());
        if (!pair.contains(draft.debtorMembershipId()) || !pair.contains(draft.creditorMembershipId()))
            throw validation("debtorMembershipId", "The debtor and creditor must be the position's two members");
        return new Parties(draft.debtorMembershipId(), draft.creditorMembershipId(), null, null);
    }

    /**
     * Who the proposer acts for. Shared: they must be one of the two parties. Business: the employee acts for
     * themself; an active owner/admin other than the employee acts for the business. An employee proposal needs such
     * a representative to exist, since nobody may confirm their own reimbursement.
     */
    private String proposerRole(GroupMembership me, Parties parties, ExpenseGroup group) {
        if (!parties.business()) {
            if (involved(me.getId(), parties.debtor(), parties.creditor())) return GroupSettlement.MEMBER;
            throw notParty(me, "Only the two members of this pair can propose its settlement");
        }
        if (me.getId().equals(parties.employee())) {
            requireRepresentative(group.getId(), parties.employee());
            return GroupSettlement.MEMBER;
        }
        if (me.isManager()) return GroupSettlement.BUSINESS;
        throw notParty(me, "Only the employee or an owner/admin acting for the business can propose this");
    }

    /**
     * Confirm/reject belong to the counterpart, cancel to the proposer. Shared: the other member. Business: if the
     * employee proposed, an active owner/admin other than the employee; if a representative proposed, the employee,
     * and that representative must still be an active owner/admin when the employee confirms.
     */
    private void requireResponder(GroupMembership me, Long proposer, String represented, Parties parties,
                                  Action action, Locked locked) {
        boolean self = me.getId().equals(proposer);
        if (action == Action.CANCEL) {
            if (!self) throw notParty(me, "Only the proposer can cancel this proposal");
            return;
        }
        if (self)
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.SELF_CONFIRMATION_FORBIDDEN,
                    "You cannot confirm or reject your own proposal; the counterpart must respond (or cancel it)");
        if (!parties.business()) {
            if (!involved(me.getId(), parties.debtor(), parties.creditor()))
                throw notParty(me, "Only the other member of this pair can respond");
            return;
        }
        Long employee = parties.employee();
        if (GroupSettlement.MEMBER.equals(represented)) {
            if (me.getId().equals(employee))
                throw new ApiException(HttpStatus.CONFLICT, ErrorCode.SELF_CONFIRMATION_FORBIDDEN,
                        "Nobody can confirm their own reimbursement");
            if (!me.isManager())
                throw notParty(me, "Only an active owner/admin other than the employee can respond for the business");
            return;
        }
        if (!me.getId().equals(employee)) throw notParty(me, "Only the employee can respond to this proposal");
        GroupMembership representative = locked.membership(proposer);
        if (action == Action.CONFIRM && (representative == null || !representative.isManager()))
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_REPRESENTATIVE_REQUIRED,
                    "The proposer no longer acts for the business; reject this and ask a current owner/admin to "
                            + "propose again");
    }

    private void requireRepresentative(Long groupId, Long employee) {
        boolean exists = memberships.findActiveManagers(groupId).stream().anyMatch(m -> !m.getId().equals(employee));
        if (!exists)
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_REPRESENTATIVE_REQUIRED,
                    "Another active owner or admin must act for the business; the owner can appoint an admin first");
    }

    /** Active non-parties learn they are not a party (403); former members cannot tell the record exists (404). */
    private static ApiException notParty(GroupMembership me, String message) {
        if (!me.isActive()) return settlementNotFound();
        return new ApiException(HttpStatus.FORBIDDEN, ErrorCode.SETTLEMENT_PARTY_REQUIRED, message);
    }

    // ---------------------------------------------------------------- ledger, lots and allocations

    /**
     * +1 when an event whose debtor is {@code debtor} runs first-to-second: lower owes higher on a shared pair, the
     * business (null member) owes the employee on a claim. Matches the signed convention of the expense ledger.
     */
    static int direction(GroupPosition position, Long debtor) {
        Long first = GroupPosition.BUSINESS_CLAIM.equals(position.getKind()) ? null : position.getLowerMembershipId();
        return Objects.equals(first, debtor) ? 1 : -1;
    }

    /** Current amount the settlement's debtor owes its creditor on the position (zero or negative if not owed). */
    private BigDecimal owed(GroupPosition position, Parties parties) {
        BigDecimal signed = BigDecimal.ZERO;
        for (GroupFinancialEvent event : events.findByPositionIdOrderByIdAsc(position.getId()))
            signed = signed.add(direction(position, event.getDebtorMembershipId()) > 0
                    ? event.getAmount() : event.getAmount().negate());
        return signed.multiply(BigDecimal.valueOf(parties.debtDirection(position))).setScale(2);
    }

    /** One open lot: the unpaid remainder of a source event, plus the opposite events that reduced it since the last
     *  receipt that touched it. */
    static final class Lot {
        final GroupFinancialEvent source;
        final int direction;
        BigDecimal remaining;
        final List<Offset> offsets = new ArrayList<>();

        Lot(GroupFinancialEvent source, int direction, BigDecimal remaining) {
            this.source = source;
            this.direction = direction;
            this.remaining = remaining;
        }
    }

    record Offset(GroupFinancialEvent by, BigDecimal amount) {}

    /**
     * Reconstructs the open lots of a position by processing its events in ID order. Each event first offsets the
     * oldest opposite-direction lots; any remainder opens a new lot. Offsets by expense/compensation events are kept
     * as netting provenance on the reduced lot until a SETTLEMENT event (whose receipt reported them) touches it.
     * After processing, all open lots run in one direction and sum to the outstanding balance.
     */
    static List<Lot> openLots(GroupPosition position, List<GroupFinancialEvent> history) {
        List<Lot> open = new ArrayList<>();
        for (GroupFinancialEvent event : history) {
            int dir = direction(position, event.getDebtorMembershipId());
            BigDecimal left = event.getAmount();
            boolean settlement = GroupFinancialEvent.SETTLEMENT.equals(event.getEventType());
            for (Lot lot : open) {
                if (left.signum() == 0) break;
                if (lot.direction != -dir || lot.remaining.signum() == 0) continue;
                BigDecimal taken = lot.remaining.min(left);
                lot.remaining = lot.remaining.subtract(taken);
                left = left.subtract(taken);
                if (settlement) lot.offsets.clear();
                else lot.offsets.add(new Offset(event, taken));
            }
            open.removeIf(lot -> lot.remaining.signum() == 0);
            if (left.signum() > 0) open.add(new Lot(event, dir, left));
        }
        return open;
    }

    /** Oldest-first allocation of a confirmed amount over the open lots in the paid debt's direction. */
    static List<GroupSettlementReceiptAllocation> allocate(Long receiptId, List<Lot> open, int debtDirection,
                                                           BigDecimal amount) {
        List<GroupSettlementReceiptAllocation> rows = new ArrayList<>();
        BigDecimal left = amount;
        for (Lot lot : open) {
            if (left.signum() == 0) break;
            if (lot.direction != debtDirection) continue;
            BigDecimal taken = lot.remaining.min(left);
            left = left.subtract(taken);
            rows.add(allocation(receiptId, rows.size() + 1, GroupSettlementReceiptAllocation.SETTLED_LOT, lot.source,
                    null, taken));
            for (Offset offset : lot.offsets)
                rows.add(allocation(receiptId, rows.size() + 1, GroupSettlementReceiptAllocation.NETTING_OFFSET,
                        offset.by(), lot.source.getId(), offset.amount()));
        }
        if (left.signum() != 0)
            throw new IllegalStateException("Open lots do not cover the confirmed settlement amount");
        return rows;
    }

    private static GroupSettlementReceiptAllocation allocation(Long receiptId, int line, String kind,
                                                               GroupFinancialEvent source, Long lotEventId,
                                                               BigDecimal amount) {
        GroupSettlementReceiptAllocation row = new GroupSettlementReceiptAllocation();
        row.setReceiptId(receiptId);
        row.setLineNumber(line);
        row.setAllocationKind(kind);
        row.setSourceEventId(source.getId());
        row.setLotEventId(lotEventId);
        row.setExpenseId(source.getExpenseId());
        row.setExpenseRevision(source.getExpenseRevision());
        row.setAmount(amount.setScale(2));
        return row;
    }

    private void advance(GroupPosition position, Instant now) {
        position.setRevision(position.getRevision() + 1);
        position.setUpdatedAt(now);
        positions.saveAndFlush(position);
    }

    private static GroupFinancialEvent event(GroupPosition position, String type, Long businessEntityId, Long debtor,
                                             Long creditor, BigDecimal amount, Instant now) {
        GroupFinancialEvent event = new GroupFinancialEvent();
        event.setGroupId(position.getGroupId());
        event.setPositionId(position.getId());
        event.setPositionRevision(position.getRevision());
        event.setEventType(type);
        event.setBusinessEntityId(businessEntityId);
        event.setDebtorMembershipId(debtor);
        event.setCreditorMembershipId(creditor);
        event.setAmount(amount);
        event.setCreatedAt(now);
        return event;
    }

    private GroupSettlementTransition transition(Long groupId, Long settlementId, Long compensationId, String from,
                                                 String to, long revision, Long actor, String cause, Instant now) {
        GroupSettlementTransition row = new GroupSettlementTransition();
        row.setGroupId(groupId);
        row.setSettlementId(settlementId);
        row.setCompensationId(compensationId);
        row.setFromState(from);
        row.setToState(to);
        row.setRevision(revision);
        row.setActorMembershipId(actor);
        row.setCause(cause);
        row.setCreatedAt(now);
        return transitions.saveAndFlush(row);
    }

    // ---------------------------------------------------------------- parsing

    record ProposalDraft(Long positionId, Long expectedPositionRevision, Long debtorMembershipId,
                         Long creditorMembershipId, Long employeeMembershipId, String direction, BigDecimal amount,
                         LocalDate transactionDate, String description) {}

    record ProposalPayload(String schema, Long groupId, Long positionId, Long expectedPositionRevision,
                           Long debtorMembershipId, Long creditorMembershipId, Long employeeMembershipId,
                           String direction, String amount, String transactionDate, String description) {}

    record TransitionPayload(String schema, Long groupId, Long resourceId, Long expectedRevision,
                             Long expectedBasisRevision) {}

    record CompensationPayload(String schema, Long groupId, Long settlementId, Long expectedReceiptRevision,
                               String amount, String transactionDate, String reason) {}

    /** Shared shape: debtor + creditor. Business shape: employee + direction. Mixing the two is rejected. */
    private static ProposalDraft parseProposal(JsonNode json) {
        StrictBody body = StrictBody.of(json, "positionId", "expectedPositionRevision", "debtorMembershipId",
                "creditorMembershipId", "employeeMembershipId", "direction", "amount", "transactionDate",
                "description");
        Long positionId = body.id("positionId");
        Long expected = body.revision("expectedPositionRevision");
        boolean shared = body.has("debtorMembershipId") || body.has("creditorMembershipId");
        boolean business = body.has("employeeMembershipId") || body.has("direction");
        Long debtor = null;
        Long creditor = null;
        Long employee = null;
        String direction = null;
        if (shared && business) {
            body.reject("employeeMembershipId",
                    "Use debtor/creditor for a shared pair or employee/direction for a business claim, not both");
        } else if (business) {
            employee = body.id("employeeMembershipId");
            direction = body.text("direction", true);
            if (direction != null && !GroupSettlement.BUSINESS_TO_EMPLOYEE.equals(direction)
                    && !GroupSettlement.EMPLOYEE_TO_BUSINESS.equals(direction))
                body.reject("direction", "Direction must be BUSINESS_TO_EMPLOYEE or EMPLOYEE_TO_BUSINESS");
        } else if (shared) {
            debtor = body.id("debtorMembershipId");
            creditor = body.id("creditorMembershipId");
            if (debtor != null && debtor.equals(creditor))
                body.reject("creditorMembershipId", "Debtor and creditor must be different members");
        } else {
            body.reject("debtorMembershipId",
                    "Provide debtor/creditor (shared) or employeeMembershipId/direction (business)");
        }
        BigDecimal rawAmount = body.decimal("amount", true);
        LocalDate date = date(body);
        String description = description(body);
        body.throwIfInvalid();
        BigDecimal amount = GroupSplit.amount("amount", rawAmount, false);
        return new ProposalDraft(positionId, expected, debtor, creditor, employee, direction, amount, date,
                description);
    }

    private static LocalDate date(StrictBody body) {
        String text = body.text("transactionDate", true);
        if (text == null) return null;
        try {
            LocalDate date = LocalDate.parse(text);
            if (date.getYear() >= 1000 && date.getYear() <= 9999) return date;
        } catch (DateTimeParseException ignored) {
            // reported below
        }
        body.reject("transactionDate", "Transaction date must be a valid YYYY-MM-DD date");
        return null;
    }

    private static String description(StrictBody body) {
        String raw = body.text("description", false);
        if (raw == null) return null;
        String trimmed = raw.strip();
        if (trimmed.isEmpty()) return null;
        if (trimmed.length() > 500) body.reject("description", "Description must be at most 500 characters");
        return trimmed;
    }

    private static String reason(StrictBody body) {
        String raw = body.text("reason", true);
        if (raw == null) return null;
        String trimmed = raw.strip();
        if (trimmed.isEmpty()) body.reject("reason", "Reason is required");
        else if (trimmed.length() > 500) body.reject("reason", "Reason must be at most 500 characters");
        return trimmed;
    }

    // ---------------------------------------------------------------- errors and directory

    private static ApiException validation(String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, "Request validation failed",
                Map.of(field, message));
    }

    static ApiException positionNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.GROUP_POSITION_NOT_FOUND, "Group position not found");
    }

    static ApiException settlementNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.GROUP_SETTLEMENT_NOT_FOUND, "Settlement not found");
    }

    static ApiException compensationNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.GROUP_SETTLEMENT_NOT_FOUND,
                "Settlement compensation not found");
    }

    private static ApiException positionStale() {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.POSITION_STALE,
                "The balance between these parties changed. Reload and try again");
    }

    private static ApiException stateInvalid(String state) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.SETTLEMENT_STATE_INVALID,
                "This proposal is " + state + " and can no longer change");
    }

    private static ApiException exceedsBalance(BigDecimal owed) {
        String detail = owed.signum() > 0 ? "at most " + owed.toPlainString() + " is outstanding in this direction"
                : "nothing is outstanding in this direction";
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.SETTLEMENT_EXCEEDS_BALANCE,
                "The settlement exceeds the current balance: " + detail);
    }

    private static ApiException exceedsReceipt(BigDecimal uncompensated) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.COMPENSATION_EXCEEDS_RECEIPT,
                "The compensation exceeds the receipt's uncompensated amount of " + uncompensated.toPlainString());
    }

    /** Membership ID to minimal public identity; a null member on a business record is the business entity. */
    private final class Directory {
        private final ExpenseGroup group;
        private final Map<Long, Long> userOf = new HashMap<>();
        private final GroupViews.People people;

        Directory(ExpenseGroup group, Collection<Long> membershipIds) {
            this.group = group;
            Set<Long> ids = new LinkedHashSet<>();
            membershipIds.stream().filter(Objects::nonNull).filter(id -> id > 0).forEach(ids::add);
            if (!ids.isEmpty()) memberships.findAllById(ids).forEach(m -> userOf.put(m.getId(), m.getUserId()));
            people = views.people(userOf.values());
        }

        PositionParty party(Long membershipId, Long businessEntityId) {
            if (membershipId == null)
                return new PositionParty("BUSINESS", null, null, null, group.getId(), businessEntityId,
                        group.getName());
            PersonRef person = people.of(userOf.get(membershipId));
            return new PositionParty("MEMBER", membershipId, person == null ? null : person.username(),
                    person == null ? null : person.displayName(), null, null, null);
        }
    }
}
