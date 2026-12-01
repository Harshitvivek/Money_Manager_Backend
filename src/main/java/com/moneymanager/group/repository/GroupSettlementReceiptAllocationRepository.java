package com.moneymanager.group.repository;

import com.moneymanager.group.entity.GroupSettlementReceiptAllocation;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface GroupSettlementReceiptAllocationRepository
        extends JpaRepository<GroupSettlementReceiptAllocation, Long> {
    List<GroupSettlementReceiptAllocation> findByReceiptIdOrderByLineNumberAsc(Long receiptId);
}