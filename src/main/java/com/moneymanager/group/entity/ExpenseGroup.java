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

/** A shared or business expense group. Type and currency are immutable; groups are archived, never deleted. */
@Entity
@Table(name = "expense_groups")
@Getter @Setter @NoArgsConstructor
public class ExpenseGroup {
    public static final String ACTIVE = "ACTIVE";
    public static final String ARCHIVED = "ARCHIVED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(nullable = false, length = 100)
    private String name;
    @Column(length = 500)
    private String description;
    @Column(name = "group_type", nullable = false, length = 20, updatable = false)
    private String groupType;
    @Column(nullable = false, length = 3, updatable = false, columnDefinition = "char(3)")
    private String currency;
    @Column(nullable = false, length = 10)
    private String status;
    @Column(nullable = false)
    private long revision;
    @Column(name = "created_by_user_id", nullable = false, updatable = false)
    private Long createdByUserId;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @Column(name = "archived_at")
    private Instant archivedAt;

    public boolean isActive() {
        return ACTIVE.equals(status);
    }
}
