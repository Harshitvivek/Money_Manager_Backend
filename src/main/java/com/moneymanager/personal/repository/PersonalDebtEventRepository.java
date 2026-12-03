package com.moneymanager.personal.repository;

import com.moneymanager.personal.entity.PersonalDebtEvent;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PersonalDebtEventRepository extends JpaRepository<PersonalDebtEvent, Long> {
    @Query("select event.origin.id, coalesce(sum(event.signedAmount), 0) from PersonalDebtEvent event "
            + "where event.user.id = :userId and event.origin.id in :originIds group by event.origin.id")
    List<Object[]> signedOutstanding(@Param("userId") Long userId, @Param("originIds") Collection<Long> originIds);

    String POSITION = "select event.origin.id, coalesce(sum(event.signedAmount), 0), coalesce(sum(case when event.eventKind "
            + "<> com.moneymanager.personal.entity.DebtEventKind.PAYMENT then event.signedAmount else 0 end), 0) "
            + "from PersonalDebtEvent event where event.user.id = :userId ";

    /** Rows of (origin ID, signed outstanding, signed basis) for every direct-personal origin: one statement. */
    @Query(POSITION + "group by event.origin.id")
    List<Object[]> positionsForUser(@Param("userId") Long userId);

    @Query(POSITION + "and event.origin.id = :originId group by event.origin.id")
    List<Object[]> position(@Param("userId") Long userId, @Param("originId") Long originId);

    @Query("select coalesce(sum(event.signedAmount), 0) from PersonalDebtEvent event "
            + "where event.user.id = :userId and event.origin.id = :originId")
    BigDecimal outstanding(@Param("userId") Long userId, @Param("originId") Long originId);

    /** The obligation basis: everything except payments, so corrections never rewrite settlement history. */
    @Query("select coalesce(sum(event.signedAmount), 0) from PersonalDebtEvent event where event.user.id = :userId "
            + "and event.origin.id = :originId and event.eventKind <> com.moneymanager.personal.entity.DebtEventKind.PAYMENT")
    BigDecimal basis(@Param("userId") Long userId, @Param("originId") Long originId);

    @Query("select event from PersonalDebtEvent event join fetch event.transaction "
            + "where event.user.id = :userId and event.origin.id = :originId order by event.positionRevision")
    List<PersonalDebtEvent> findForOrigin(@Param("userId") Long userId, @Param("originId") Long originId);

    @Query(value = "select event from PersonalDebtEvent event join fetch event.transaction "
            + "where event.user.id = :userId and event.origin.id = :originId order by event.positionRevision, event.id",
            countQuery = "select count(event) from PersonalDebtEvent event "
                    + "where event.user.id = :userId and event.origin.id = :originId")
    Page<PersonalDebtEvent> findPageForOrigin(@Param("userId") Long userId, @Param("originId") Long originId,
                                             Pageable pageable);
}
