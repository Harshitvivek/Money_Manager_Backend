package com.moneymanager.group.repository;

import com.moneymanager.group.entity.GroupSettlementCompensation;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GroupSettlementCompensationRepository extends JpaRepository<GroupSettlementCompensation, Long> {
    Optional<GroupSettlementCompensation> findByIdAndGroupId(Long id, Long groupId);

    List<GroupSettlementCompensation> findByOriginalReceiptIdOrderByIdAsc(Long originalReceiptId);

    /** Locks the given compensation proposals of one group in ascending ID. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from GroupSettlementCompensation c where c.groupId = :groupId and c.id in :ids order by c.id")
    List<GroupSettlementCompensation> lockByGroupAndIds(@Param("groupId") Long groupId,
                                                        @Param("ids") Collection<Long> ids);

    /** Locks the PENDING compensation proposals of one receipt in ascending ID. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from GroupSettlementCompensation c where c.originalReceiptId = :receiptId "
            + "and c.state = 'PENDING' order by c.id")
    List<GroupSettlementCompensation> lockPendingForReceipt(@Param("receiptId") Long receiptId);

    @Query("""
            select coalesce(sum(c.amount), 0) from GroupSettlementCompensation c
            where c.groupId = :groupId and c.state = 'CONFIRMED'
              and c.transactionDate >= :fromDate and c.transactionDate <= :toDate
              and (:memberId is null or c.debtorMembershipId = :memberId or c.creditorMembershipId = :memberId)
            """)
    BigDecimal reportConfirmedAmount(@Param("groupId") Long groupId, @Param("fromDate") LocalDate fromDate,
                                     @Param("toDate") LocalDate toDate, @Param("memberId") Long memberId);

    @Query("""
            select coalesce(sum(c.amount), 0) from GroupSettlementCompensation c
            where c.groupId = :groupId and c.state = 'CONFIRMED' and c.businessEntityId is not null
              and c.debtorMembershipId is null and c.transactionDate >= :fromDate and c.transactionDate <= :toDate
              and (:memberId is null or c.debtorMembershipId = :memberId or c.creditorMembershipId = :memberId)
            """)
    BigDecimal reportBusinessCompensations(@Param("groupId") Long groupId, @Param("fromDate") LocalDate fromDate,
                                           @Param("toDate") LocalDate toDate, @Param("memberId") Long memberId);
}