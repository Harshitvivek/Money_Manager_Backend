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
import org.hibernate.annotations.Immutable;

/** The stable business party of one BUSINESS_EXPENSES group. It is never a member or a personal account. */
@Entity
@Immutable
@Table(name = "group_business_entities")
@Getter @Setter @NoArgsConstructor
public class GroupBusinessEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "group_id", nullable = false, updatable = false)
    private Long groupId;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
