package com.moneymanager.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Opt-in Groups identity. Username, user code and user reference are immutable once written. */
@Entity
@Table(name = "group_identities")
@Getter @Setter @NoArgsConstructor
public class GroupIdentity {
    @Id
    @Column(name = "user_id")
    private Long userId;
    @Column(nullable = false, length = 30, updatable = false)
    private String username;
    @Column(name = "user_code", nullable = false, length = 27, updatable = false, columnDefinition = "char(27)")
    private String userCode;
    @Column(name = "group_user_ref", nullable = false, length = 29, updatable = false, columnDefinition = "char(29)")
    private String groupUserRef;
    @Column(name = "activated_at", nullable = false, updatable = false)
    private Instant activatedAt;
}
