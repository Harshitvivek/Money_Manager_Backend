package com.moneymanager.auth.service;

import com.moneymanager.auth.dto.AuthDtos.LoginResponse;
import com.moneymanager.auth.dto.AuthDtos.UserProfile;
import com.moneymanager.auth.entity.RefreshToken;
import com.moneymanager.auth.repository.RefreshTokenRepository;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.security.JwtService;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TokenService {
    private final RefreshTokenRepository tokens;
    private final UserRepository users;
    private final SecretService secrets;
    private final JwtService jwt;
    private final Duration refreshExpiry;
    private final boolean otpEnabled;

    public TokenService(RefreshTokenRepository tokens, UserRepository users, SecretService secrets, JwtService jwt,
                        @Value("${app.jwt.refresh-token-expiry:24h}") Duration refreshExpiry,
                        @Value("${app.otp.enabled:false}") boolean otpEnabled) {
        if (refreshExpiry == null || refreshExpiry.isNegative() || refreshExpiry.isZero()) {
            throw new IllegalStateException("JWT_REFRESH_TOKEN_EXPIRY must be a positive duration");
        }
        this.tokens = tokens;
        this.users = users;
        this.secrets = secrets;
        this.jwt = jwt;
        this.refreshExpiry = refreshExpiry;
        this.otpEnabled = otpEnabled;
    }

    public record IssuedTokens(LoginResponse response, String refreshToken) {}

    @Transactional(propagation = Propagation.MANDATORY)
    public IssuedTokens issue(User user) {
        Instant now = Instant.now();
        String raw = secrets.generateRefreshToken();
        RefreshToken token = new RefreshToken();
        token.setUser(user);
        token.setTokenHash(secrets.hashToken(raw));
        token.setCreatedAt(now);
        token.setExpiresAt(now.plus(refreshExpiry));
        tokens.save(token);
        return new IssuedTokens(new LoginResponse(jwt.createAccessToken(user.getId()), "Bearer",
                jwt.expiresInSeconds(), new UserProfile(user.getId(), user.getMobileNumber(),
                user.isMobileVerified(), user.getStatus())), raw);
    }

    @Transactional(noRollbackFor = ApiException.class)
    public IssuedTokens rotate(String raw) {
        String hash = tokenHash(raw);
        Long userId = tokens.findUserIdByTokenHash(hash).orElseThrow(this::invalid);
        User user = users.findByIdForUpdate(userId).orElseThrow(this::invalid);
        RefreshToken token = tokens.findByTokenHash(hash).orElseThrow(this::invalid);
        if (token.isRevoked()) {
            tokens.revokeAll(userId, Instant.now());
            throw new ApiException(HttpStatus.UNAUTHORIZED, ErrorCode.REFRESH_TOKEN_REVOKED, "Refresh token revoked");
        }
        if (!Instant.now().isBefore(token.getExpiresAt())) {
            token.setRevoked(true);
            token.setRevokedAt(Instant.now());
            throw new ApiException(HttpStatus.UNAUTHORIZED, ErrorCode.REFRESH_TOKEN_EXPIRED, "Refresh token expired");
        }
        if ((otpEnabled && !user.isMobileVerified()) || !"ACTIVE".equals(user.getStatus())) {
            tokens.revokeAll(userId, Instant.now());
            throw invalid();
        }
        token.setRevoked(true);
        token.setRevokedAt(Instant.now());
        return issue(user);
    }

    @Transactional
    public void logout(String raw) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        String hash = secrets.hashToken(raw);
        Long userId = tokens.findUserIdByTokenHash(hash).orElse(null);
        if (userId == null) {
            return;
        }
        users.findByIdForUpdate(userId);
        tokens.findByTokenHash(hash).ifPresent(token -> {
            token.setRevoked(true);
            token.setRevokedAt(Instant.now());
        });
    }

    public Duration refreshExpiry() {
        return refreshExpiry;
    }

    private String tokenHash(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > 256) {
            throw invalid();
        }
        return secrets.hashToken(raw);
    }

    private ApiException invalid() {
        return new ApiException(HttpStatus.UNAUTHORIZED, ErrorCode.REFRESH_TOKEN_REVOKED, "Invalid refresh token");
    }
}