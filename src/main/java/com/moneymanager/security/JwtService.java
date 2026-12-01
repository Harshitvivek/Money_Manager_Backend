package com.moneymanager.security;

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

@Service
public class JwtService {
    private final SecretKey key;
    private final Duration accessExpiry;

    public JwtService(@Value("${app.jwt.secret}") String secret,
                      @Value("${app.jwt.access-token-expiry:24h}") Duration accessExpiry) {
        validateSigningSecret(secret);
        if (accessExpiry == null || accessExpiry.isNegative() || accessExpiry.isZero()) {
            throw new IllegalStateException("JWT_ACCESS_TOKEN_EXPIRY must be a positive duration");
        }
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        this.key = Keys.hmacShaKeyFor(bytes);
        this.accessExpiry = accessExpiry;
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

    public String createAccessToken(Long userId) {
        Instant now = Instant.now();
        return Jwts.builder().subject(userId.toString()).issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(accessExpiry))).signWith(key).compact();
    }

    public Long parseUserId(String token) {
        Claims claims = Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
        if (claims.getExpiration() == null) {
            throw new IllegalArgumentException("Access token requires an expiry");
        }
        return Long.valueOf(claims.getSubject());
    }

    public long expiresInSeconds() {
        return accessExpiry.toSeconds();
    }
}