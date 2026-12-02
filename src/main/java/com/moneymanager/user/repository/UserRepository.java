package com.moneymanager.user.repository;

import com.moneymanager.user.entity.User;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByMobileNumber(String mobileNumber);
    boolean existsByMobileNumber(String mobileNumber);

    @Query("select user.id from User user where user.mobileNumber = :mobileNumber")
    Optional<Long> findIdByMobileNumber(@Param("mobileNumber") String mobileNumber);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select user from User user where user.id = :id")
    Optional<User> findByIdForUpdate(@Param("id") Long id);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update User user set user.displayName = :displayName, user.updatedAt = :updatedAt where user.id = :id")
    int updateDisplayName(@Param("id") Long id, @Param("displayName") String displayName,
                          @Param("updatedAt") Instant updatedAt);
}