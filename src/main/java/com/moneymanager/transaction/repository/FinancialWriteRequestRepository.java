package com.moneymanager.transaction.repository;

import com.moneymanager.transaction.entity.FinancialWriteRequest;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface FinancialWriteRequestRepository extends JpaRepository<FinancialWriteRequest, Long> {
    Optional<FinancialWriteRequest> findByUserIdAndKeyHash(Long userId, String keyHash);
}