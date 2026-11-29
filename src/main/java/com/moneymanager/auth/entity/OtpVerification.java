package com.moneymanager.auth.entity;

import jakarta.persistence.*;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "otp_verifications", uniqueConstraints = @UniqueConstraint(columnNames = {"mobile_number", "purpose"}))
@Getter @Setter @NoArgsConstructor
public class OtpVerification {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "mobile_number", nullable = false, length = 16)
    private String mobileNumber;
    @Column(nullable = false, length = 30)
    private String purpose;
    @Column(name = "otp_hash", nullable = false, length = 64)
    private String otpHash;
    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;
    @Column(nullable = false)
    private boolean consumed;
    @Column(nullable = false)
    private int attempts;
    @Column(name = "last_sent_at", nullable = false)
    private Instant lastSentAt;
    @Column(name = "window_started_at", nullable = false)
    private Instant windowStartedAt;
    @Column(name = "requests_in_window", nullable = false)
    private int requestsInWindow;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}