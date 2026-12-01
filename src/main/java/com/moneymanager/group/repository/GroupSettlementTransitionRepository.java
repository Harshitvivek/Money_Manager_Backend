package com.moneymanager.group.repository;

import com.moneymanager.group.entity.GroupSettlementTransition;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface GroupSettlementTransitionRepository extends JpaRepository<GroupSettlementTransition, Long> {
    List<GroupSettlementTransition> findBySettlementIdOrderByIdAsc(Long settlementId);

    List<GroupSettlementTransition> findByCompensationIdOrderByIdAsc(Long compensationId);
}