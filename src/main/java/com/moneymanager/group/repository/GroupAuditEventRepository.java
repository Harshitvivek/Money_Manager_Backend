package com.moneymanager.group.repository;

import com.moneymanager.group.entity.GroupAuditEvent;
import java.util.Collection;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GroupAuditEventRepository extends JpaRepository<GroupAuditEvent, Long> {
    @Query("select e from GroupAuditEvent e where e.groupId = :groupId and e.eventType in :types")
    Page<GroupAuditEvent> findVisible(@Param("groupId") Long groupId, @Param("types") Collection<String> types,
                                      Pageable pageable);

    /** A former member's own membership history: only events whose subject is their membership. */
    @Query("select e from GroupAuditEvent e where e.groupId = :groupId and e.subjectMembershipId = :membershipId")
    Page<GroupAuditEvent> findOwn(@Param("groupId") Long groupId, @Param("membershipId") Long membershipId,
                                  Pageable pageable);

    long countByGroupId(Long groupId);
}
