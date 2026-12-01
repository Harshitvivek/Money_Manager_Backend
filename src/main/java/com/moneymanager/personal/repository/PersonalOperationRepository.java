package com.moneymanager.personal.repository;

import com.moneymanager.personal.entity.PersonalOperation;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

public interface PersonalOperationRepository extends JpaRepository<PersonalOperation, Long> {
    Optional<PersonalOperation> findByIdAndUserId(Long id, Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<PersonalOperation> findLockedByIdAndUserId(Long id, Long userId);

    List<PersonalOperation> findByUserIdAndTransactionIdIn(Long userId, Collection<Long> transactionIds);
}
