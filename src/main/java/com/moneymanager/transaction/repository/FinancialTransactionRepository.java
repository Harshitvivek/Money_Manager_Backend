package com.moneymanager.transaction.repository;

import com.moneymanager.transaction.entity.FinancialTransaction;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.time.LocalDate;
import java.math.BigDecimal;
import java.util.List;
import com.moneymanager.dashboard.dto.DashboardResponses.RecentTransaction;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface FinancialTransactionRepository extends JpaRepository<FinancialTransaction, Long>, JpaSpecificationExecutor<FinancialTransaction> {
    Optional<FinancialTransaction> findByIdAndUserId(Long id, Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<FinancialTransaction> findLockedByIdAndUserId(Long id, Long userId);

        @Query("select transaction.type, sum(transaction.amount) from FinancialTransaction transaction "
            + "where transaction.user.id = :userId and transaction.status = com.moneymanager.transaction.entity.TransactionStatus.POSTED "
            + "and transaction.type in (com.moneymanager.transaction.entity.TransactionType.INCOME, com.moneymanager.transaction.entity.TransactionType.EXPENSE) "
            + "and transaction.transactionDate >= :fromDate and transaction.transactionDate <= :toDate group by transaction.type")
        List<Object[]> monthlyTotals(@Param("userId") Long userId, @Param("fromDate") LocalDate fromDate,
                     @Param("toDate") LocalDate toDate);

        @Query("select transaction.type, sum(transaction.amount) from FinancialTransaction transaction "
            + "where transaction.user.id = :userId and transaction.status = com.moneymanager.transaction.entity.TransactionStatus.POSTED "
            + "and transaction.type in (com.moneymanager.transaction.entity.TransactionType.LEND, com.moneymanager.transaction.entity.TransactionType.BORROW) "
            + "group by transaction.type")
        List<Object[]> loanTotals(@Param("userId") Long userId);

        @Query("select coalesce(sum(transaction.amount), 0), count(transaction.id) from FinancialTransaction transaction "
            + "where transaction.user.id = :userId and transaction.status = com.moneymanager.transaction.entity.TransactionStatus.POSTED "
            + "and transaction.type = :type and transaction.transactionDate >= :fromDate and transaction.transactionDate <= :toDate")
        List<Object[]> reportMonthlyTotals(@Param("userId") Long userId, @Param("type") com.moneymanager.transaction.entity.TransactionType type,
                                          @Param("fromDate") LocalDate fromDate, @Param("toDate") LocalDate toDate);

        @Query("select category.id, category.name, coalesce(sum(transaction.amount), 0), count(transaction.id) "
            + "from FinancialTransaction transaction join transaction.category category "
            + "where transaction.user.id = :userId and transaction.status = com.moneymanager.transaction.entity.TransactionStatus.POSTED "
            + "and transaction.type = :type and transaction.transactionDate >= :fromDate and transaction.transactionDate <= :toDate "
            + "group by category.id, category.name order by sum(transaction.amount) desc, category.name asc")
        List<Object[]> categoryTotals(@Param("userId") Long userId, @Param("type") com.moneymanager.transaction.entity.TransactionType type,
                                      @Param("fromDate") LocalDate fromDate, @Param("toDate") LocalDate toDate);

        @Query("select new com.moneymanager.dashboard.dto.DashboardResponses$RecentTransaction(transaction.id, transaction.type, "
            + "transaction.amount, transaction.transactionDate, transaction.createdAt, transaction.status, "
            + "coalesce(source.name, destination.name), source.name, destination.name, person.name, category.name, transaction.description) "
            + "from FinancialTransaction transaction left join transaction.sourceAccount source "
            + "left join transaction.destinationAccount destination left join transaction.personAccount person "
            + "left join transaction.category category where transaction.user.id = :userId "
            + "order by transaction.transactionDate desc, transaction.createdAt desc, transaction.id desc")
        List<RecentTransaction> recentForDashboard(@Param("userId") Long userId, Pageable pageable);
}