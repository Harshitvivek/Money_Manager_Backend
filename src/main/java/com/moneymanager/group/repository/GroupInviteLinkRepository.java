package com.moneymanager.group.repository;

import com.moneymanager.group.entity.GroupInviteLink;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GroupInviteLinkRepository extends JpaRepository<GroupInviteLink, Long> {
    Page<GroupInviteLink> findByGroupId(Long groupId, Pageable pageable);

    Optional<GroupInviteLink> findByCodeHash(String codeHash);

    Optional<GroupInviteLink> findByCreatorMembershipIdAndClientRequestId(Long creatorMembershipId, String clientRequestId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select l from GroupInviteLink l where l.id = :id and l.groupId = :groupId")
    Optional<GroupInviteLink> lockByIdAndGroup(@Param("id") Long id, @Param("groupId") Long groupId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select l from GroupInviteLink l where l.groupId = :groupId and l.status = 'ACTIVE' order by l.id")
    List<GroupInviteLink> lockAllActive(@Param("groupId") Long groupId);
}
