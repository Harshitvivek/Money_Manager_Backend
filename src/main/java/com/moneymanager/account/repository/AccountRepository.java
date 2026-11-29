package com.moneymanager.account.repository;

import com.moneymanager.account.entity.Account;
import com.moneymanager.account.entity.AccountGroup;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;

public interface AccountRepository extends JpaRepository<Account, Long>, JpaSpecificationExecutor<Account> {
    Optional<Account> findByIdAndUserId(Long id, Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Account> findLockedByIdAndUserId(Long id, Long userId);

    boolean existsByUserIdAndAccountGroupAndNameKey(Long userId, AccountGroup accountGroup, String nameKey);

    boolean existsByUserIdAndAccountGroupAndNameKeyAndIdNot(Long userId, AccountGroup accountGroup,
                                                             String nameKey, Long id);
}