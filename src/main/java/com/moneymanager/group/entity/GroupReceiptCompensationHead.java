package com.moneymanager.group.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Mutable compensation head of one receipt: starts at revision 0 / 0.00; advanced by each confirmed compensation. */
@Entity
@Table(name = "group_receipt_compensation_heads")
@Getter @Setter @NoArgsConstructor
public class GroupReceiptCompensationHead {
    @Id
    @Column(name = "receipt_id")
    private Long receiptId;
    @Column(name = "group_id", nullable = false, updatable = false)
    private Long groupId;
    @Column(nullable = false)
    private long revision;
    @Column(name = "compensated_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal compensatedAmount;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}