package com.moneymanager.user.entity;

import jakarta.persistence.*;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "users")
@Getter @Setter @NoArgsConstructor
public class User {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "mobile_number", nullable = false, unique = true, length = 16)
    private String mobileNumber;
    @Column(name = "password_hash", nullable = false, length = 100)
    private String passwordHash;
    @Column(name = "mobile_verified", nullable = false)
    private boolean mobileVerified;
    @Column(nullable = false, length = 20)
    private String status;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @Column(name = "display_name", length = 100)
    private String displayName;
    @Column(name = "last_login_at")
    private Instant lastLoginAt;
    @Column(name = "authentication_version", nullable = false)
    private long authenticationVersion;
}