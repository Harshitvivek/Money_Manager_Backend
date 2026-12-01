package com.moneymanager.group.repository;

import com.moneymanager.group.entity.GroupReceiptCompensationHead;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GroupReceiptCompensationHeadRepository extends JpaRepository<GroupReceiptCompensationHead, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select h from GroupReceiptCompensationHead h where h.receiptId = :receiptId")
    Optional<GroupReceiptCompensationHead> lock(@Param("receiptId") Long receiptId);

    List<GroupReceiptCompensationHead> findByReceiptIdIn(Collection<Long> receiptIds);
}