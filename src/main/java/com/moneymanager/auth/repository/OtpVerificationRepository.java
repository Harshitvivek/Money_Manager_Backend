package com.moneymanager.auth.repository;

import com.moneymanager.auth.entity.OtpVerification;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

public interface OtpVerificationRepository extends JpaRepository<OtpVerification, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<OtpVerification> findByMobileNumberAndPurpose(String mobileNumber, String purpose);
}