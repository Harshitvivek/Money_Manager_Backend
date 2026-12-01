package com.moneymanager.user.repository;

import com.moneymanager.user.entity.GroupIdentityRateLimit;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GroupIdentityRateLimitRepository extends JpaRepository<GroupIdentityRateLimit, GroupIdentityRateLimit.Key> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select counter from GroupIdentityRateLimit counter where counter.id = :id")
    Optional<GroupIdentityRateLimit> findForUpdate(@Param("id") GroupIdentityRateLimit.Key id);
}
