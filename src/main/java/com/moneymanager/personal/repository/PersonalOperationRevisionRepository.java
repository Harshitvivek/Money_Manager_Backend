package com.moneymanager.personal.repository;

import com.moneymanager.personal.entity.PersonalOperationRevision;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PersonalOperationRevisionRepository extends JpaRepository<PersonalOperationRevision, Long> {
    List<PersonalOperationRevision> findByUserIdAndOperationIdOrderByRevisionAsc(Long userId, Long operationId);
}
