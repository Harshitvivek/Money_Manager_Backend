package com.moneymanager.group.repository;

import com.moneymanager.group.entity.GroupExpense;
import com.moneymanager.group.entity.GroupMembership;
import jakarta.persistence.LockModeType;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GroupExpenseRepository extends JpaRepository<GroupExpense, Long> {
    Optional<GroupExpense> findByIdAndGroupId(Long id, Long groupId);

    /** Locks the expense head (after memberships and category, before positions in lock order). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from GroupExpense e where e.id = :id and e.groupId = :groupId")
    Optional<GroupExpense> lockByIdAndGroupId(@Param("id") Long id, @Param("groupId") Long groupId);

    /**
     * Filtered list ordered by date then ID, newest first. {@code viewer} (nullable) restricts the result to expenses the
     * viewer authored or appeared in at any revision; {@code participant} filters on the current revision's allocations.
     */
    @Query(value = """
            select e from GroupExpense e where e.groupId = :groupId
              and (:fromDate is null or e.transactionDate >= :fromDate)
              and (:toDate is null or e.transactionDate <= :toDate)
              and (:categoryId is null or e.groupCategoryId = :categoryId)
              and (:authorId is null or e.authorMembershipId = :authorId)
              and (:status is null or e.status = :status)
              and (:memberId is null or e.authorMembershipId = :memberId or exists (select 1 from GroupExpenseAllocation fm
                   where fm.expenseId = e.id and fm.revision = e.revision and fm.membershipId = :memberId))
              and (:participantId is null or exists (select 1 from GroupExpenseAllocation a where a.expenseId = e.id
                   and a.revision = e.revision and a.membershipId = :participantId))
              and (:viewerId is null or e.authorMembershipId = :viewerId or exists (select 1 from GroupExpenseAllocation v
                   where v.expenseId = e.id and v.membershipId = :viewerId))
              and (:searchTerm is null or lower(e.description) like lower(concat('%', :searchTerm, '%')))
            order by e.transactionDate desc, e.id desc""",
            countQuery = """
            select count(e) from GroupExpense e where e.groupId = :groupId
              and (:fromDate is null or e.transactionDate >= :fromDate)
              and (:toDate is null or e.transactionDate <= :toDate)
              and (:categoryId is null or e.groupCategoryId = :categoryId)
              and (:authorId is null or e.authorMembershipId = :authorId)
              and (:status is null or e.status = :status)
              and (:memberId is null or e.authorMembershipId = :memberId or exists (select 1 from GroupExpenseAllocation fm
                   where fm.expenseId = e.id and fm.revision = e.revision and fm.membershipId = :memberId))
              and (:participantId is null or exists (select 1 from GroupExpenseAllocation a where a.expenseId = e.id
                   and a.revision = e.revision and a.membershipId = :participantId))
              and (:viewerId is null or e.authorMembershipId = :viewerId or exists (select 1 from GroupExpenseAllocation v
                   where v.expenseId = e.id and v.membershipId = :viewerId))
              and (:searchTerm is null or lower(e.description) like lower(concat('%', :searchTerm, '%')))""")
    Page<GroupExpense> search(@Param("groupId") Long groupId, @Param("fromDate") LocalDate fromDate,
                              @Param("toDate") LocalDate toDate, @Param("categoryId") Long categoryId,
                              @Param("authorId") Long authorId, @Param("status") String status,
                              @Param("memberId") Long memberId,
                              @Param("participantId") Long participantId, @Param("viewerId") Long viewerId,
                              @Param("searchTerm") String searchTerm,
                              Pageable pageable);

    @Query("""
            select count(e), coalesce(sum(case when e.status = 'POSTED' then e.amount else 0 end), 0),
                   coalesce(sum(case when e.status = 'POSTED' then 1 else 0 end), 0)
            from GroupExpense e where e.groupId = :groupId
              and e.transactionDate >= :fromDate and e.transactionDate <= :toDate
              and (:categoryId is null or e.groupCategoryId = :categoryId)
              and (:status is null or e.status = :status)
              and (:memberId is null or e.authorMembershipId = :memberId or exists
                   (select a.id from GroupExpenseAllocation a where a.expenseId = e.id
                    and a.revision = e.revision and a.membershipId = :memberId))
              and (:viewerId is null or e.authorMembershipId = :viewerId or exists
                   (select a.id from GroupExpenseAllocation a where a.expenseId = e.id
                    and a.membershipId = :viewerId))
            """)
    List<Object[]> reportTotals(@Param("groupId") Long groupId, @Param("fromDate") LocalDate fromDate,
                                @Param("toDate") LocalDate toDate, @Param("categoryId") Long categoryId,
                                @Param("memberId") Long memberId, @Param("status") String status,
                                @Param("viewerId") Long viewerId);

    @Query("""
            select e.authorMembershipId, sum(e.amount) from GroupExpense e where e.groupId = :groupId
              and e.status = 'POSTED' and e.transactionDate >= :fromDate and e.transactionDate <= :toDate
              and (:categoryId is null or e.groupCategoryId = :categoryId)
              and (:status is null or e.status = :status)
              and (:memberId is null or e.authorMembershipId = :memberId or exists
                   (select a.id from GroupExpenseAllocation a where a.expenseId = e.id
                    and a.revision = e.revision and a.membershipId = :memberId))
              and (:viewerId is null or e.authorMembershipId = :viewerId or exists
                   (select a.id from GroupExpenseAllocation a where a.expenseId = e.id
                    and a.membershipId = :viewerId))
            group by e.authorMembershipId
            """)
    List<Object[]> reportPaidByMember(@Param("groupId") Long groupId, @Param("fromDate") LocalDate fromDate,
                                      @Param("toDate") LocalDate toDate, @Param("categoryId") Long categoryId,
                                      @Param("memberId") Long memberId, @Param("status") String status,
                                      @Param("viewerId") Long viewerId);

    @Query(value = """
            select e from GroupExpense e, GroupMembership m
            where m.userId = :userId and m.groupId = e.groupId
              and (m.status = 'ACTIVE' or e.authorMembershipId = m.id or exists
                   (select a.id from GroupExpenseAllocation a where a.expenseId = e.id and a.membershipId = m.id))
            order by e.updatedAt desc, e.id desc
            """, countQuery = """
            select count(e) from GroupExpense e, GroupMembership m
            where m.userId = :userId and m.groupId = e.groupId
              and (m.status = 'ACTIVE' or e.authorMembershipId = m.id or exists
                   (select a.id from GroupExpenseAllocation a where a.expenseId = e.id and a.membershipId = m.id))
            """)
    Page<GroupExpense> dashboardRecent(@Param("userId") Long userId, Pageable pageable);

    @Query("select e.authorMembershipId, sum(e.amount) from GroupExpense e where e.groupId = :groupId "
            + "and e.status = 'POSTED' group by e.authorMembershipId")
    List<Object[]> paidByAuthor(@Param("groupId") Long groupId);

    @Query("select count(e), coalesce(sum(e.amount), 0) from GroupExpense e where e.groupId = :groupId "
            + "and e.status = 'POSTED'")
    List<Object[]> postedTotals(@Param("groupId") Long groupId);
}
