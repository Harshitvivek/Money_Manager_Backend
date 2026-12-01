package com.moneymanager.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "group_identity_rate_limits")
@Getter @Setter @NoArgsConstructor
public class GroupIdentityRateLimit {
    @EmbeddedId
    private Key id;
    @Column(name = "window_started_at", nullable = false)
    private Instant windowStartedAt;
    @Column(name = "request_count", nullable = false)
    private int requestCount;

    @Embeddable
    @Getter @Setter @NoArgsConstructor @EqualsAndHashCode
    public static class Key implements Serializable {
        @Column(name = "user_id")
        private Long userId;
        @Column(length = 20)
        private String scope;

        public Key(Long userId, String scope) {
            this.userId = userId;
            this.scope = scope;
        }
    }
}
