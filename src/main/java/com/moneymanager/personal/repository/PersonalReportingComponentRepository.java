package com.moneymanager.personal.repository;

import com.moneymanager.personal.entity.PersonalReportingComponent;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PersonalReportingComponentRepository extends JpaRepository<PersonalReportingComponent, Long> {
    @Query("select component from PersonalReportingComponent component join fetch component.category "
            + "join component.operation operation where component.user.id = :userId and operation.id in :operationIds "
            + "and component.revision = operation.revision")
    List<PersonalReportingComponent> currentForOperations(@Param("userId") Long userId,
                                                          @Param("operationIds") Collection<Long> operationIds);

    @Query("select coalesce(sum(component.amount), 0), count(component.id) from PersonalReportingComponent component "
            + "join component.operation operation where component.user.id = :userId "
            + "and operation.status = com.moneymanager.transaction.entity.TransactionStatus.POSTED "
            + "and component.revision = operation.revision "
            + "and component.expenseDate >= :fromDate and component.expenseDate <= :toDate")
    List<Object[]> currentExpenseTotals(@Param("userId") Long userId, @Param("fromDate") LocalDate fromDate,
                                        @Param("toDate") LocalDate toDate);

    @Query("select category.id, category.name, coalesce(sum(component.amount), 0), count(component.id) "
            + "from PersonalReportingComponent component join component.operation operation join component.category category "
            + "where component.user.id = :userId "
            + "and operation.status = com.moneymanager.transaction.entity.TransactionStatus.POSTED "
            + "and component.revision = operation.revision "
            + "and component.expenseDate >= :fromDate and component.expenseDate <= :toDate "
            + "group by category.id, category.name")
    List<Object[]> currentCategoryTotals(@Param("userId") Long userId, @Param("fromDate") LocalDate fromDate,
                                         @Param("toDate") LocalDate toDate);
}
