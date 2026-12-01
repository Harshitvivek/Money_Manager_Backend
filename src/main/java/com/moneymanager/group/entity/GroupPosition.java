package com.moneymanager.group.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Canonical member pair (SHARED_PAIR) or business-entity/employee claim (BUSINESS_CLAIM) within one group. It carries
 * a revision but no balance: the balance is the sum of its {@link GroupFinancialEvent}s.
 */
@Entity
@Table(name = "group_positions")
@Getter @Setter @NoArgsConstructor
public class GroupPosition {
    public static final String SHARED_PAIR = "SHARED_PAIR";
    public static final String BUSINESS_CLAIM = "BUSINESS_CLAIM";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "group_id", nullable = false, updatable = false)
    private Long groupId;
    @Column(nullable = false, updatable = false, length = 20)
    private String kind;
    @Column(name = "lower_membership_id", updatable = false)
    private Long lowerMembershipId;
    @Column(name = "higher_membership_id", updatable = false)
    private Long higherMembershipId;
    @Column(name = "business_entity_id", updatable = false)
    private Long businessEntityId;
    @Column(name = "employee_membership_id", updatable = false)
    private Long employeeMembershipId;
    @Column(nullable = false)
    private long revision;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
