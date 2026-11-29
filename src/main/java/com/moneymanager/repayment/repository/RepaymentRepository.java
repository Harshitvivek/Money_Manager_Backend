package com.moneymanager.repayment.repository;

import com.moneymanager.repayment.entity.Repayment;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RepaymentRepository extends JpaRepository<Repayment, Long> {
    Optional<Repayment> findByIdAndUserId(Long id, Long userId);
    Page<Repayment> findByUserId(Long userId, Pageable pageable);
    Page<Repayment> findByUserIdAndOriginalTransactionId(Long userId, Long transactionId, Pageable pageable);

    @Query("select coalesce(sum(repayment.amount), 0) from Repayment repayment "
            + "where repayment.user.id = :userId and repayment.originalTransaction.id = :transactionId "
            + "and repayment.repaymentTransaction.status = com.moneymanager.transaction.entity.TransactionStatus.POSTED")
    BigDecimal totalRepaid(@Param("userId") Long userId, @Param("transactionId") Long transactionId);

    @Query("select repayment.originalTransaction.id, sum(repayment.amount) from Repayment repayment "
            + "where repayment.user.id = :userId and repayment.originalTransaction.id in :transactionIds "
            + "and repayment.repaymentTransaction.status = com.moneymanager.transaction.entity.TransactionStatus.POSTED "
            + "group by repayment.originalTransaction.id")
    List<Object[]> totalsForOriginals(@Param("userId") Long userId, @Param("transactionIds") List<Long> transactionIds);

        @Query("select repayment.originalTransaction.type, sum(repayment.amount) from Repayment repayment "
                        + "where repayment.user.id = :userId "
                        + "and repayment.originalTransaction.status = com.moneymanager.transaction.entity.TransactionStatus.POSTED "
                        + "and repayment.repaymentTransaction.status = com.moneymanager.transaction.entity.TransactionStatus.POSTED "
                        + "group by repayment.originalTransaction.type")
        List<Object[]> totalsByLoanType(@Param("userId") Long userId);
}