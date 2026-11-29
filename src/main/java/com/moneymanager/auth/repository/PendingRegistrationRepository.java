package com.moneymanager.auth.repository;

import com.moneymanager.auth.entity.PendingRegistration;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

public interface PendingRegistrationRepository extends JpaRepository<PendingRegistration, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<PendingRegistration> findByMobileNumber(String mobileNumber);
}