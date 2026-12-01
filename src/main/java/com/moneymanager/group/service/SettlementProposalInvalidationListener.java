package com.moneymanager.group.service;

import com.moneymanager.group.entity.GroupPosition;
import com.moneymanager.group.repository.GroupPositionRepository;
import com.moneymanager.group.service.PendingSettlementProposalInvalidator.PositionInvalidation;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Production settlement integration hook. For every expense revision that changes positions it verifies, inside the
 * posting transaction, that the positions belong to the group, then hands their advanced revisions to every
 * {@link PendingSettlementProposalInvalidator}. Until the settlement module registers an invalidator no proposal can
 * exist, so nothing is invalidated; position revisions are still advanced, which already makes any proposal carrying an
 * older expected position revision stale. Any failure rolls the whole expense write back.
 */
@Component
public class SettlementProposalInvalidationListener implements GroupPositionChangeListener {
    private static final Logger log = LoggerFactory.getLogger(SettlementProposalInvalidationListener.class);

    private final GroupPositionRepository positions;
    private final ObjectProvider<PendingSettlementProposalInvalidator> invalidators;

    public SettlementProposalInvalidationListener(GroupPositionRepository positions,
                                                  ObjectProvider<PendingSettlementProposalInvalidator> invalidators) {
        this.positions = positions;
        this.invalidators = invalidators;
    }

    @Override
    public void onPositionsChanged(PositionChange change) {
        if (!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Settlement invalidation must run inside the expense write transaction");
        List<Long> ids = change.positionIds();
        if (ids == null || ids.isEmpty()) return;
        Map<Long, GroupPosition> found = positions.findAllById(ids).stream()
                .collect(Collectors.toMap(GroupPosition::getId, Function.identity()));
        Map<Long, Long> revisions = new LinkedHashMap<>();
        for (Long id : ids.stream().sorted().distinct().toList()) {
            GroupPosition position = found.get(id);
            if (position == null || !position.getGroupId().equals(change.groupId()))
                throw new IllegalStateException("Changed position " + id + " is not in group " + change.groupId());
            revisions.put(id, position.getRevision());
        }
        PositionInvalidation invalidation = new PositionInvalidation(change.groupId(), change.expenseId(),
                change.expenseRevision(), change.cause(), Collections.unmodifiableMap(revisions));
        int invalidated = invalidators.orderedStream()
                .mapToInt(invalidator -> invalidator.invalidatePendingProposals(invalidation)).sum();
        log.debug("Group {} expense {} revision {} ({}) changed {} position(s); {} pending proposal(s) invalidated",
                change.groupId(), change.expenseId(), change.expenseRevision(), change.cause(), revisions.size(),
                invalidated);
    }
}
