package com.moneymanager.group.repository;

import com.moneymanager.group.entity.GroupPosition;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GroupPositionRepository extends JpaRepository<GroupPosition, Long> {
    /** Locks the payer's existing positions with the given members in ascending ID (after memberships in lock order). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from GroupPosition p where p.groupId = :groupId and p.kind = :kind and ("
            + "(p.lowerMembershipId = :payer and p.higherMembershipId in :others) or "
            + "(p.higherMembershipId = :payer and p.lowerMembershipId in :others)) order by p.id")
    List<GroupPosition> lockPayerPairs(@Param("groupId") Long groupId, @Param("kind") String kind,
                                       @Param("payer") Long payer, @Param("others") Collection<Long> others);

    @Query("select p from GroupPosition p where p.groupId = :groupId "
            + "and (:membershipId is null or p.lowerMembershipId = :membershipId or p.higherMembershipId = :membershipId "
            + "or p.employeeMembershipId = :membershipId) "
            + "order by p.lowerMembershipId, p.higherMembershipId, p.employeeMembershipId, p.id")
    List<GroupPosition> findForGroup(@Param("groupId") Long groupId, @Param("membershipId") Long membershipId);

    /** Locks the business entity's claim position with one employee (after memberships and category in lock order). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from GroupPosition p where p.groupId = :groupId and p.kind = 'BUSINESS_CLAIM' "
            + "and p.businessEntityId = :businessEntityId and p.employeeMembershipId = :employeeId")
    Optional<GroupPosition> lockClaim(@Param("groupId") Long groupId, @Param("businessEntityId") Long businessEntityId,
                                      @Param("employeeId") Long employeeId);

    /** Locks one position of the group (settlement writes: after memberships, before settlement rows). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from GroupPosition p where p.id = :id and p.groupId = :groupId")
    Optional<GroupPosition> lockByIdAndGroup(@Param("id") Long id, @Param("groupId") Long groupId);

    Optional<GroupPosition> findByIdAndGroupId(Long id, Long groupId);
}