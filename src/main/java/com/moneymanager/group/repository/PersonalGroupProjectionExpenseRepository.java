package com.moneymanager.group.repository;

import com.moneymanager.group.entity.PersonalGroupProjectionExpense;
import java.time.LocalDate;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PersonalGroupProjectionExpenseRepository extends JpaRepository<PersonalGroupProjectionExpense, Long> {
    @Query("select coalesce(sum(expense.amount), 0), count(expense.projectionHeadId) "
            + "from PersonalGroupProjectionExpense expense where expense.userId = :userId and expense.amount > 0 "
            + "and expense.expenseDate >= :fromDate and expense.expenseDate <= :toDate")
    List<Object[]> currentExpenseTotals(@Param("userId") Long userId, @Param("fromDate") LocalDate fromDate,
                                        @Param("toDate") LocalDate toDate);

    @Query("select category.id, category.name, coalesce(sum(expense.amount), 0), count(expense.projectionHeadId) "
            + "from PersonalGroupProjectionExpense expense join expense.category category "
            + "where expense.userId = :userId and expense.amount > 0 "
            + "and expense.expenseDate >= :fromDate and expense.expenseDate <= :toDate "
            + "group by category.id, category.name")
    List<Object[]> currentCategoryTotals(@Param("userId") Long userId, @Param("fromDate") LocalDate fromDate,
                                         @Param("toDate") LocalDate toDate);
}
