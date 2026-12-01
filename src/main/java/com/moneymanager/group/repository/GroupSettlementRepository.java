package com.moneymanager.group.repository;

import com.moneymanager.group.entity.GroupSettlement;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GroupSettlementRepository extends JpaRepository<GroupSettlement, Long> {
    Optional<GroupSettlement> findByIdAndGroupId(Long id, Long groupId);

    /** Locks the PENDING proposals on the given positions in ascending ID (after the positions in lock order). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from GroupSettlement s where s.positionId in :positionIds and s.state = 'PENDING' order by s.id")
    List<GroupSettlement> lockPendingOnPositions(@Param("positionIds") Collection<Long> positionIds);

    /** Locks the given proposals of one group in ascending ID. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from GroupSettlement s where s.groupId = :groupId and s.id in :ids order by s.id")
    List<GroupSettlement> lockByGroupAndIds(@Param("groupId") Long groupId, @Param("ids") Collection<Long> ids);

    /**
     * Caller-visible proposals, newest first. {@code membershipId} restricts to proposals where that membership is a
     * party, the proposer or the responder (former members' view).
     */
    @Query("select s from GroupSettlement s where s.groupId = :groupId "
            + "and (:membershipId is null or s.debtorMembershipId = :membershipId "
            + "or s.creditorMembershipId = :membershipId or s.proposerMembershipId = :membershipId "
            + "or s.respondedByMembershipId = :membershipId) "
            + "and (:state is null or s.state = :state) and (:positionId is null or s.positionId = :positionId) "
            + "order by s.id desc")
    Page<GroupSettlement> findVisible(@Param("groupId") Long groupId, @Param("membershipId") Long membershipId,
                                      @Param("state") String state, @Param("positionId") Long positionId,
                                      Pageable pageable);
}