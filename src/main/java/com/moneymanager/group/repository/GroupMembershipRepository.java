package com.moneymanager.group.repository;

import com.moneymanager.group.entity.GroupMembership;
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

public interface GroupMembershipRepository extends JpaRepository<GroupMembership, Long> {
    Optional<GroupMembership> findByGroupIdAndUserId(Long groupId, Long userId);

    Optional<GroupMembership> findByIdAndGroupId(Long id, Long groupId);

    Page<GroupMembership> findByUserId(Long userId, Pageable pageable);

    @Query("select m from GroupMembership m where m.userId = :userId and m.groupId in :groupIds")
    List<GroupMembership> findByUserIdAndGroupIds(@Param("userId") Long userId,
                                                  @Param("groupIds") Collection<Long> groupIds);

    Page<GroupMembership> findByGroupId(Long groupId, Pageable pageable);

    Page<GroupMembership> findByGroupIdAndStatus(Long groupId, String status, Pageable pageable);

    long countByGroupIdAndStatus(Long groupId, String status);

    /** Active owner/admins of a group (read under the group lock by callers that need a stable answer). */
    @Query("select m from GroupMembership m where m.groupId = :groupId and m.status = 'ACTIVE' "
            + "and m.role in ('OWNER', 'ADMIN') order by m.id")
    List<GroupMembership> findActiveManagers(@Param("groupId") Long groupId);

    /** Locks in ascending membership ID, the global order for membership rows within one group. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from GroupMembership m where m.groupId = :groupId and m.id in :ids order by m.id")
    List<GroupMembership> lockByGroupAndIds(@Param("groupId") Long groupId, @Param("ids") Collection<Long> ids);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from GroupMembership m where m.groupId = :groupId and m.userId = :userId")
    Optional<GroupMembership> lockByGroupAndUser(@Param("groupId") Long groupId, @Param("userId") Long userId);
}
