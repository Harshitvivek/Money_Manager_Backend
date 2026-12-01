package com.moneymanager.group.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;import org.hibernate.annotations.Immutable;

/**
 * Immutable receipt allocation. SETTLED_LOT rows (oldest lot first) sum to the receipt amount; NETTING_OFFSET rows
 * name an opposite-direction source event that had already reduced the settled lot {@code lotEventId}.
 */
@Entity
@Immutable
@Table(name = "group_settlement_receipt_allocations")
@Getter @Setter @NoArgsConstructor
public class GroupSettlementReceiptAllocation {
    public static final String SETTLED_LOT = "SETTLED_LOT";
    public static final String NETTING_OFFSET = "NETTING_OFFSET";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "receipt_id", nullable = false, updatable = false)
    private Long receiptId;
    @Column(name = "line_number", nullable = false, updatable = false)
    private int lineNumber;
    @Column(name = "allocation_kind", nullable = false, updatable = false, length = 16)
    private String allocationKind;
    @Column(name = "source_event_id", nullable = false, updatable = false)
    private Long sourceEventId;
    @Column(name = "lot_event_id", updatable = false)
    private Long lotEventId;
    @Column(name = "expense_id", updatable = false)
    private Long expenseId;
    @Column(name = "expense_revision", updatable = false)
    private Long expenseRevision;
    @Column(nullable = false, updatable = false, precision = 19, scale = 2)
    private BigDecimal amount;
}