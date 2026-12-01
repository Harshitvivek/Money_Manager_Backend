package com.moneymanager.transaction.service;

import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.transaction.entity.TransactionType;
import com.moneymanager.transaction.repository.FinancialTransactionRepository;
import java.util.Collection;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Old clients validate transaction types against a closed enum. Once a user owns any server-managed kind, reads that
 * can contain it require {@code X-Financial-Contract: 2}; legacy users keep the unchanged responses.
 */
@Component
public class FinancialContractGuard {
    public static final String HEADER = "X-Financial-Contract";
    public static final String CURRENT_VERSION = "2";
    private static final Set<TransactionType> NEW_KINDS = Set.of(TransactionType.ON_BEHALF, TransactionType.DEBT_PAYMENT,
            TransactionType.GROUP_EXPENSE, TransactionType.GROUP_SETTLEMENT);
    private final FinancialTransactionRepository transactions;

    public FinancialContractGuard(FinancialTransactionRepository transactions) {
        this.transactions = transactions;
    }

    public static boolean supportsCurrent(String contract) {
        return contract != null && CURRENT_VERSION.equals(contract.strip());
    }

    public void requireReadable(Long userId, String contract) {
        if (supportsCurrent(contract)) return;
        // Every DEBT_PAYMENT settles an ON_BEHALF origin and transactions are never deleted, so one probe suffices.
        if (transactions.existsByUserIdAndType(userId, TransactionType.ON_BEHALF)) throw upgradeRequired();
    }

    /** Re-checks the rows actually returned, closing the race with a concurrent first new-kind write. */
    public void requireReadable(String contract, Collection<TransactionType> returnedTypes) {
        if (!supportsCurrent(contract) && returnedTypes.stream().anyMatch(NEW_KINDS::contains)) throw upgradeRequired();
    }

    private ApiException upgradeRequired() {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.CLIENT_UPGRADE_REQUIRED,
                "This app version cannot display newer transaction kinds; reload or update the app");
    }
}
