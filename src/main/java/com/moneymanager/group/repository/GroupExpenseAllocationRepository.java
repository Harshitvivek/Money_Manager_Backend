package com.moneymanager.group.repository;

import com.moneymanager.group.entity.GroupExpenseAllocation;
import java.util.Collection;
import java.util.List;
import java.time.LocalDate;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GroupExpenseAllocationRepository extends JpaRepository<GroupExpenseAllocation, Long> {
    List<GroupExpenseAllocation> findByExpenseIdAndRevisionOrderByMembershipIdAsc(Long expenseId, long revision);

    List<GroupExpenseAllocation> findByExpenseIdAndRevisionInOrderByRevisionAscMembershipIdAsc(Long expenseId,
                                                                                             Collection<Long> revisions);

    /** Whether the member appeared in any revision of the expense. */
    boolean existsByExpenseIdAndMembershipId(Long expenseId, Long membershipId);

    /** Current-revision allocations of the given expenses. */
    @Query("select a from GroupExpenseAllocation a, GroupExpense e where a.expenseId = e.id and a.revision = e.revision "
            + "and e.id in :expenseIds order by a.expenseId, a.membershipId")
    List<GroupExpenseAllocation> findCurrent(@Param("expenseIds") Collection<Long> expenseIds);

    /** Lifetime share of each member over the current revisions of posted expenses. */
    @Query("select a.membershipId, sum(a.amount) from GroupExpenseAllocation a, GroupExpense e where a.expenseId = e.id "
            + "and a.revision = e.revision and e.groupId = :groupId and e.status = 'POSTED' group by a.membershipId")
    List<Object[]> shareByMember(@Param("groupId") Long groupId);

    @Query("""
            select a.membershipId, sum(a.amount) from GroupExpenseAllocation a, GroupExpense e
            where a.expenseId = e.id and a.revision = e.revision and e.groupId = :groupId
              and e.status = 'POSTED' and e.transactionDate >= :fromDate and e.transactionDate <= :toDate
              and (:categoryId is null or e.groupCategoryId = :categoryId)
              and (:status is null or e.status = :status)
              and (:memberId is null or e.authorMembershipId = :memberId or exists
                   (select selected.id from GroupExpenseAllocation selected where selected.expenseId = e.id
                    and selected.revision = e.revision and selected.membershipId = :memberId))
              and (:viewerId is null or e.authorMembershipId = :viewerId or exists
                   (select visible.id from GroupExpenseAllocation visible where visible.expenseId = e.id
                    and visible.membershipId = :viewerId))
              and (:viewerId is null or a.membershipId = :viewerId)
            group by a.membershipId
            """)
    List<Object[]> reportShareByMember(@Param("groupId") Long groupId, @Param("fromDate") LocalDate fromDate,
                                       @Param("toDate") LocalDate toDate, @Param("categoryId") Long categoryId,
                                       @Param("memberId") Long memberId, @Param("status") String status,
                                       @Param("viewerId") Long viewerId);
}
