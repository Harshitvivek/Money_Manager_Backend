package com.moneymanager.security;

import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import javax.crypto.SecretKey;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class JwtService {
    private final SecretKey key;
    private final Duration accessExpiry;
    private final UserRepository users;

    public JwtService(@Value("${app.jwt.secret}") String secret,
                      @Value("${app.jwt.access-token-expiry:24h}") Duration accessExpiry,
                      UserRepository users) {
        validateSigningSecret(secret);
        if (accessExpiry == null || accessExpiry.isNegative() || accessExpiry.isZero()) {
            throw new IllegalStateException("JWT_ACCESS_TOKEN_EXPIRY must be a positive duration");
        }
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        this.key = Keys.hmacShaKeyFor(bytes);
        this.accessExpiry = accessExpiry;
        this.users = users;
    }

    public static void validateSigningSecret(String secret) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("JWT_SECRET is required and must be cryptographically random");
        }
        // A repeated key appears inside its doubled value with both ends removed.
        if (secret.getBytes(StandardCharsets.UTF_8).length < 32
                || secret.codePoints().distinct().limit(8).count() < 8
                || (secret + secret).substring(1, secret.length() * 2 - 1).contains(secret)) {
            throw new IllegalStateException("JWT_SECRET must be at least 32 UTF-8 bytes, use at least 8 distinct "
                    + "characters, and not repeat a shorter pattern");
        }
    }

    @Transactional
    public String createAccessToken(Long userId) {
        User user = users.findByIdForUpdate(userId).orElseThrow(() -> new IllegalArgumentException("Invalid user"));
        Instant now = Instant.now();
        return Jwts.builder().subject(userId.toString()).issuedAt(Date.from(now))
                .claim("authVersion", user.getAuthenticationVersion())
                .expiration(Date.from(now.plus(accessExpiry))).signWith(key).compact();
    }

    public record AccessClaims(Long userId, long authenticationVersion) {}

    public AccessClaims parseAccessToken(String token) {
        Claims claims = Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
        if (claims.getExpiration() == null) {
            throw new IllegalArgumentException("Access token requires an expiry");
        }
        Object version = claims.get("authVersion");
        if (!(version instanceof Integer) && !(version instanceof Long)) {
            throw new IllegalArgumentException("Access token requires an authentication version");
        }
        long value = ((Number) version).longValue();
        Long userId = Long.valueOf(claims.getSubject());
        if (value < 0 || userId < 1) throw new IllegalArgumentException("Invalid access token claims");
        return new AccessClaims(userId, value);
    }

    public long expiresInSeconds() {
        return accessExpiry.toSeconds();
    }
}