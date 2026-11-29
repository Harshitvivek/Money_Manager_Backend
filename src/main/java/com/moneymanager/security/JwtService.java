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
                      @Value("${app.jwt.access-token-expiry:15m}") Duration accessExpiry) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < 32 || accessExpiry.isNegative() || accessExpiry.isZero()) {
            throw new IllegalStateException("JWT_SECRET must be at least 32 bytes and expiry must be positive");
        }
        this.key = Keys.hmacShaKeyFor(bytes);
        this.accessExpiry = accessExpiry;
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