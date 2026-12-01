package com.moneymanager.transaction.repository;

import com.moneymanager.transaction.entity.AccountEntry;
import com.moneymanager.transaction.entity.EntryKind;
import com.moneymanager.account.dto.AccountLedgerTotal;
import java.math.BigDecimal;
import java.util.List;
import java.time.Instant;
import java.time.LocalDate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AccountEntryRepository extends JpaRepository<AccountEntry, Long> {
    @Query("select coalesce(sum(entry.signedAmount), 0) from AccountEntry entry where entry.user.id = :userId and entry.account.id = :accountId")
    BigDecimal sumForAccount(@Param("userId") Long userId, @Param("accountId") Long accountId);

        @Query("select new com.moneymanager.account.dto.AccountLedgerTotal(account.id, account.name, account.accountGroup, "
            + "account.accountType, account.status, account.openingBalance, coalesce(sum(entry.signedAmount), 0)) "
            + "from Account account left join AccountEntry entry on entry.account = account and entry.user.id = :userId "
            + "where account.user.id = :userId and account.accountGroup in "
            + "(com.moneymanager.account.entity.AccountGroup.MONEY, com.moneymanager.account.entity.AccountGroup.PERSON) "
            + "group by account.id, account.name, account.accountGroup, account.accountType, account.status, account.openingBalance "
            + "order by account.name, account.id")
        List<AccountLedgerTotal> totalsForFinancialAccounts(@Param("userId") Long userId);

    List<AccountEntry> findByUserIdAndTransactionIdAndRevisionAndEntryKind(Long userId, Long transactionId,
                                                                          int revision, EntryKind entryKind);

    List<AccountEntry> findByUserIdAndAccountIdOrderByIdAsc(Long userId, Long accountId);

    @Query("select entry from AccountEntry entry join fetch entry.account where entry.user.id = :userId "
            + "and entry.transaction.id in :transactionIds order by entry.id")
    List<AccountEntry> findForTransactions(@Param("userId") Long userId,
                                           @Param("transactionIds") java.util.Collection<Long> transactionIds);

    /** Statement queries date each entry by its effective date; legacy entries (null) use the transaction date. */
    String EFFECTIVE_DATE = "coalesce(entry.effectiveDate, transaction.transactionDate)";

    @Query("select coalesce(sum(entry.signedAmount), 0) from AccountEntry entry join entry.transaction transaction "
            + "where entry.user.id = :userId and entry.account.id = :accountId "
            + "and " + EFFECTIVE_DATE + " < :fromDate")
    BigDecimal sumBeforeDate(@Param("userId") Long userId, @Param("accountId") Long accountId,
                             @Param("fromDate") LocalDate fromDate);

    @Query("select coalesce(sum(entry.signedAmount), 0) from AccountEntry entry join entry.transaction transaction "
            + "where entry.user.id = :userId and entry.account.id = :accountId "
            + "and " + EFFECTIVE_DATE + " >= :fromDate and " + EFFECTIVE_DATE + " <= :toDate")
    BigDecimal sumForPeriod(@Param("userId") Long userId, @Param("accountId") Long accountId,
                            @Param("fromDate") LocalDate fromDate, @Param("toDate") LocalDate toDate);

    @Query("select entry from AccountEntry entry join fetch entry.transaction transaction "
            + "join fetch entry.account account where entry.user.id = :userId and entry.account.id = :accountId "
            + "and " + EFFECTIVE_DATE + " >= :fromDate and " + EFFECTIVE_DATE + " <= :toDate "
            + "order by " + EFFECTIVE_DATE + " asc, transaction.createdAt asc, entry.id asc")
    Page<AccountEntry> statementEntries(@Param("userId") Long userId, @Param("accountId") Long accountId,
                                        @Param("fromDate") LocalDate fromDate, @Param("toDate") LocalDate toDate,
                                        Pageable pageable);

    @Query("select coalesce(sum(entry.signedAmount), 0) from AccountEntry entry "
            + "join entry.transaction transaction where entry.user.id = :userId and entry.account.id = :accountId "
            + "and " + EFFECTIVE_DATE + " >= :fromDate and " + EFFECTIVE_DATE + " <= :toDate "
            + "and (" + EFFECTIVE_DATE + " < :cutoffDate "
            + "or (" + EFFECTIVE_DATE + " = :cutoffDate and transaction.createdAt < :cutoffCreatedAt) "
            + "or (" + EFFECTIVE_DATE + " = :cutoffDate and transaction.createdAt = :cutoffCreatedAt and entry.id < :cutoffEntryId))")
    BigDecimal sumBeforeStatementEntry(@Param("userId") Long userId, @Param("accountId") Long accountId,
                                       @Param("fromDate") LocalDate fromDate, @Param("toDate") LocalDate toDate,
                                       @Param("cutoffDate") LocalDate cutoffDate,
                                       @Param("cutoffCreatedAt") Instant cutoffCreatedAt,
                                       @Param("cutoffEntryId") Long cutoffEntryId);
}