package com.moneymanager.group.repository;

import com.moneymanager.group.entity.GroupSettlementReceipt;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GroupSettlementReceiptRepository extends JpaRepository<GroupSettlementReceipt, Long> {
    Optional<GroupSettlementReceipt> findBySettlementId(Long settlementId);

    List<GroupSettlementReceipt> findBySettlementIdIn(Collection<Long> settlementIds);

    @Query("""
            select coalesce(sum(r.amount), 0) from GroupSettlementReceipt r
            where r.groupId = :groupId and r.transactionDate >= :fromDate and r.transactionDate <= :toDate
              and (:memberId is null or r.debtorMembershipId = :memberId or r.creditorMembershipId = :memberId)
            """)
    BigDecimal reportConfirmedAmount(@Param("groupId") Long groupId, @Param("fromDate") LocalDate fromDate,
                                     @Param("toDate") LocalDate toDate, @Param("memberId") Long memberId);

    @Query("""
            select coalesce(sum(r.amount), 0) from GroupSettlementReceipt r
            where r.groupId = :groupId and r.businessEntityId is not null and r.debtorMembershipId is null
              and r.transactionDate >= :fromDate and r.transactionDate <= :toDate
              and (:memberId is null or r.debtorMembershipId = :memberId or r.creditorMembershipId = :memberId)
            """)
    BigDecimal reportBusinessReimbursements(@Param("groupId") Long groupId, @Param("fromDate") LocalDate fromDate,
                                            @Param("toDate") LocalDate toDate, @Param("memberId") Long memberId);

    /**
     * Employee membership IDs of business receipts that are not fully compensated: their parties may still need a
     * business representative to confirm a compensation.
     */
    @Query("select coalesce(r.debtorMembershipId, r.creditorMembershipId) from GroupSettlementReceipt r, "
            + "GroupReceiptCompensationHead h where h.receiptId = r.id and r.groupId = :groupId "
            + "and r.businessEntityId is not null and h.compensatedAmount < r.amount")
    List<Long> employeesWithOpenBusinessReceipts(@Param("groupId") Long groupId);
}