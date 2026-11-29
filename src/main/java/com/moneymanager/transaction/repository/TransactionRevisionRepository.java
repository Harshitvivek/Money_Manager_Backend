package com.moneymanager.transaction.repository;

import com.moneymanager.transaction.entity.TransactionRevision;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TransactionRevisionRepository extends JpaRepository<TransactionRevision, Long> {
}