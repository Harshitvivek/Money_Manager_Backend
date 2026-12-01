package com.moneymanager.personal.repository;

import com.moneymanager.personal.entity.PersonalDebtOrigin;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PersonalDebtOriginRepository extends JpaRepository<PersonalDebtOrigin, Long> {
    @Query("select origin from PersonalDebtOrigin origin join fetch origin.personAccount "
            + "where origin.user.id = :userId and origin.operation.id in :operationIds order by origin.id")
    List<PersonalDebtOrigin> findForOperations(@Param("userId") Long userId,
                                               @Param("operationIds") Collection<Long> operationIds);

    @Query("select origin from PersonalDebtOrigin origin join fetch origin.personAccount join fetch origin.operation operation "
            + "join fetch operation.transaction where origin.user.id = :userId order by origin.id")
    List<PersonalDebtOrigin> findAllForUser(@Param("userId") Long userId);

    @Query("select origin from PersonalDebtOrigin origin join fetch origin.personAccount join fetch origin.operation operation "
            + "join fetch operation.transaction where origin.user.id = :userId and origin.id = :originId")
    Optional<PersonalDebtOrigin> findForUser(@Param("userId") Long userId, @Param("originId") Long originId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select origin from PersonalDebtOrigin origin where origin.user.id = :userId and origin.id = :originId")
    Optional<PersonalDebtOrigin> findLocked(@Param("userId") Long userId, @Param("originId") Long originId);

    /** Locks every origin of one operation in ascending ID order (the specification's lock order). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select origin from PersonalDebtOrigin origin where origin.user.id = :userId "
            + "and origin.operation.id = :operationId order by origin.id")
    List<PersonalDebtOrigin> findLockedForOperation(@Param("userId") Long userId, @Param("operationId") Long operationId);
}
