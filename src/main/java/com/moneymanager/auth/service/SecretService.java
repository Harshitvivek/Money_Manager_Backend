package com.moneymanager.auth.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class SecretService {
    private final SecureRandom random = new SecureRandom();
    private final byte[] otpKey;

    public SecretService(@Value("${app.otp.hash-secret}") String otpSecret,
                         @Value("${app.otp.enabled:false}") boolean otpEnabled) {
        otpKey = otpSecret.getBytes(StandardCharsets.UTF_8);
        if (otpEnabled && otpKey.length < 32) {
            throw new IllegalStateException("OTP_HASH_SECRET must contain at least 32 bytes");
        }
    }

    public String generateOtp() {
        return String.format(java.util.Locale.ROOT, "%06d", random.nextInt(1_000_000));
    }

    public String generateRefreshToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public String hashToken(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    public String hashOtp(String mobile, String purpose, String otp) {
        if (otpKey.length < 32) {
            throw new IllegalStateException("OTP hashing is unavailable without an OTP secret");
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(otpKey, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal((mobile + ":" + purpose + ":" + otp)
                    .getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException exception) {
            throw new IllegalStateException("OTP hashing unavailable", exception);
        }
    }

    public boolean otpMatches(String expectedHash, String mobile, String purpose, String otp) {
        return MessageDigest.isEqual(expectedHash.getBytes(StandardCharsets.US_ASCII),
                hashOtp(mobile, purpose, otp).getBytes(StandardCharsets.US_ASCII));
    }
}