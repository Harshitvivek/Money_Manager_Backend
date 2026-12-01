package com.moneymanager.group.repository;

import com.moneymanager.group.entity.GroupBusinessEntity;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface GroupBusinessEntityRepository extends JpaRepository<GroupBusinessEntity, Long> {
    Optional<GroupBusinessEntity> findByGroupId(Long groupId);
}
