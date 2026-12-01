package com.moneymanager.group.repository;

import com.moneymanager.group.entity.GroupExpenseRevision;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.time.LocalDate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GroupExpenseRevisionRepository extends JpaRepository<GroupExpenseRevision, Long> {
    Optional<GroupExpenseRevision> findByExpenseIdAndRevision(Long expenseId, long revision);

    /** Revision history, newest first. */
    Page<GroupExpenseRevision> findByExpenseIdOrderByRevisionDesc(Long expenseId, Pageable pageable);

    @Query("select r from GroupExpenseRevision r, GroupExpense e where r.expenseId = e.id and r.revision = e.revision "
            + "and e.id in :expenseIds")
    List<GroupExpenseRevision> findCurrent(@Param("expenseIds") Collection<Long> expenseIds);

    @Query("""
            select r.groupCategoryId, r.categoryName, sum(r.amount), count(e.id)
            from GroupExpenseRevision r, GroupExpense e
            where r.expenseId = e.id and r.revision = e.revision and e.groupId = :groupId
              and e.status = 'POSTED' and e.transactionDate >= :fromDate and e.transactionDate <= :toDate
              and (:categoryId is null or e.groupCategoryId = :categoryId)
              and (:status is null or e.status = :status)
              and (:memberId is null or e.authorMembershipId = :memberId or exists
                   (select a.id from GroupExpenseAllocation a where a.expenseId = e.id
                    and a.revision = e.revision and a.membershipId = :memberId))
            group by r.groupCategoryId, r.categoryName
            """)
    List<Object[]> reportCategories(@Param("groupId") Long groupId, @Param("fromDate") LocalDate fromDate,
                                   @Param("toDate") LocalDate toDate, @Param("categoryId") Long categoryId,
                                   @Param("memberId") Long memberId, @Param("status") String status);

    @Query("""
            select r.groupCategoryId, r.categoryName, sum(e.amount), count(e.id)
            from GroupExpenseRevision r, GroupExpense e
            where r.expenseId = e.id and r.revision = e.revision and e.groupId = :groupId
              and e.authorMembershipId = :viewerId and e.status = 'POSTED'
              and e.transactionDate >= :fromDate and e.transactionDate <= :toDate
              and (:categoryId is null or e.groupCategoryId = :categoryId)
              and (:status is null or e.status = :status)
            group by r.groupCategoryId, r.categoryName
            """)
    List<Object[]> reportAuthoredCategories(@Param("groupId") Long groupId, @Param("viewerId") Long viewerId,
                                            @Param("fromDate") LocalDate fromDate, @Param("toDate") LocalDate toDate,
                                            @Param("categoryId") Long categoryId, @Param("status") String status);

    @Query("""
            select r.groupCategoryId, r.categoryName, sum(a.amount), count(distinct e.id)
            from GroupExpenseRevision r, GroupExpense e, GroupExpenseAllocation a
            where r.expenseId = e.id and r.revision = e.revision and a.expenseId = e.id
              and a.revision = e.revision and a.membershipId = :viewerId and e.authorMembershipId <> :viewerId
              and e.groupId = :groupId and e.status = 'POSTED'
              and e.transactionDate >= :fromDate and e.transactionDate <= :toDate
              and (:categoryId is null or e.groupCategoryId = :categoryId)
              and (:status is null or e.status = :status)
            group by r.groupCategoryId, r.categoryName
            """)
    List<Object[]> reportPersonalShares(@Param("groupId") Long groupId, @Param("viewerId") Long viewerId,
                                        @Param("fromDate") LocalDate fromDate, @Param("toDate") LocalDate toDate,
                                        @Param("categoryId") Long categoryId, @Param("status") String status);
}
