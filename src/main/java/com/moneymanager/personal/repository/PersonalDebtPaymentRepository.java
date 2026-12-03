package com.moneymanager.personal.repository;

import com.moneymanager.personal.entity.PersonalDebtPayment;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PersonalDebtPaymentRepository extends JpaRepository<PersonalDebtPayment, Long> {
    @Query("select payment from PersonalDebtPayment payment join fetch payment.origin origin "
            + "join fetch origin.operation join fetch payment.moneyAccount "
            + "where payment.user.id = :userId and payment.transaction.id in :transactionIds")
    List<PersonalDebtPayment> findForTransactions(@Param("userId") Long userId,
                                                  @Param("transactionIds") Collection<Long> transactionIds);

    @Query("select payment from PersonalDebtPayment payment where payment.user.id = :userId "
            + "and payment.origin.id = :originId order by payment.id")
    List<PersonalDebtPayment> findForOrigin(@Param("userId") Long userId, @Param("originId") Long originId);

    @Query("select payment from PersonalDebtPayment payment where payment.user.id = :userId "
            + "and payment.origin.id = :originId and payment.event.id in :eventIds")
    List<PersonalDebtPayment> findForEvents(@Param("userId") Long userId, @Param("originId") Long originId,
                                            @Param("eventIds") Collection<Long> eventIds);
}
