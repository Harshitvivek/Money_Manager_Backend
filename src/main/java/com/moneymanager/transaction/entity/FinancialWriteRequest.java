package com.moneymanager.transaction.entity;

import com.moneymanager.user.entity.User;
import jakarta.persistence.*;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "financial_write_requests")
@Getter @Setter @NoArgsConstructor
public class FinancialWriteRequest {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "user_id", nullable = false)
    private User user;
    @Column(name = "key_hash", nullable = false, length = 64)
    private String keyHash;
    @Column(name = "payload_hash", nullable = false, length = 64)
    private String payloadHash;
    @Column(name = "response_body", nullable = false, columnDefinition = "TEXT")
    private String responseBody;
    @Column(name = "format_version", nullable = false)
    private int formatVersion;
    @Column(name = "operation_name", length = 60)
    private String operationName;
    @Column(name = "response_status")
    private Integer responseStatus;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}