package com.moneymanager.group.repository;

import com.moneymanager.group.entity.GroupCategory;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GroupCategoryRepository extends JpaRepository<GroupCategory, Long> {
    Page<GroupCategory> findByGroupId(Long groupId, Pageable pageable);

    Page<GroupCategory> findByGroupIdAndStatus(Long groupId, String status, Pageable pageable);

    Page<GroupCategory> findByGroupIdAndNameContainingIgnoreCase(Long groupId, String name, Pageable pageable);

    Page<GroupCategory> findByGroupIdAndStatusAndNameContainingIgnoreCase(Long groupId, String status, String name,
                                                                          Pageable pageable);

    Optional<GroupCategory> findByGroupIdAndNameKey(Long groupId, String nameKey);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from GroupCategory c where c.id = :id and c.groupId = :groupId")
    Optional<GroupCategory> lockByIdAndGroup(@Param("id") Long id, @Param("groupId") Long groupId);
}
