package com.moneymanager.group.repository;

import com.moneymanager.group.entity.GroupInvitation;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GroupInvitationRepository extends JpaRepository<GroupInvitation, Long> {
    Page<GroupInvitation> findByGroupId(Long groupId, Pageable pageable);

    Page<GroupInvitation> findByTargetUserId(Long targetUserId, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from GroupInvitation i where i.id = :id and i.groupId = :groupId")
    Optional<GroupInvitation> lockByIdAndGroup(@Param("id") Long id, @Param("groupId") Long groupId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from GroupInvitation i where i.groupId = :groupId and i.targetUserId = :targetUserId "
            + "and i.status = 'PENDING'")
    Optional<GroupInvitation> lockPending(@Param("groupId") Long groupId, @Param("targetUserId") Long targetUserId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from GroupInvitation i where i.groupId = :groupId and i.status = 'PENDING' order by i.id")
    List<GroupInvitation> lockAllPending(@Param("groupId") Long groupId);
}
