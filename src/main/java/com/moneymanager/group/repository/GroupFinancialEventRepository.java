package com.moneymanager.group.repository;

import com.moneymanager.group.entity.GroupFinancialEvent;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GroupFinancialEventRepository extends JpaRepository<GroupFinancialEvent, Long> {
    /** Rows of {@code [positionId, debtorMembershipId, sum(amount)]} for every position of the group. */
    @Query("select e.positionId, e.debtorMembershipId, sum(e.amount) from GroupFinancialEvent e "
            + "where e.groupId = :groupId group by e.positionId, e.debtorMembershipId")
    List<Object[]> sumsByPositionAndDebtor(@Param("groupId") Long groupId);

    List<GroupFinancialEvent> findByExpenseIdOrderByIdAsc(Long expenseId);

    /** Every event of one position in ID order: the lot reconstruction order. */
    List<GroupFinancialEvent> findByPositionIdOrderByIdAsc(Long positionId);

    Optional<GroupFinancialEvent> findBySettlementReceiptId(Long settlementReceiptId);

    Optional<GroupFinancialEvent> findBySettlementCompensationId(Long settlementCompensationId);
}