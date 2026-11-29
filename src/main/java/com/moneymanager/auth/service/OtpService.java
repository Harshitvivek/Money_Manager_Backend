package com.moneymanager.auth.service;

import com.moneymanager.auth.entity.OtpVerification;
import com.moneymanager.auth.repository.OtpVerificationRepository;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "app.otp.enabled", havingValue = "true")
@Service
public class OtpService {
    public static final String REGISTRATION = "REGISTRATION";
    public static final String PASSWORD_RESET = "PASSWORD_RESET";
    private final OtpVerificationRepository repository;
    private final SecretService secrets;
    private final SmsService smsService;
    private final Duration cooldown;
    private final Duration window;
    private final int maxRequests;

    public OtpService(OtpVerificationRepository repository, SecretService secrets, SmsService smsService,
                      @Value("${app.otp.resend-cooldown:1m}") Duration cooldown,
                      @Value("${app.otp.request-window:1h}") Duration window,
                      @Value("${app.otp.max-requests:5}") int maxRequests) {
        if (cooldown.isNegative() || window.isNegative() || window.isZero() || maxRequests < 1) {
            throw new IllegalStateException("Invalid OTP rate limit configuration");
        }
        this.repository = repository;
        this.secrets = secrets;
        this.smsService = smsService;
        this.cooldown = cooldown;
        this.window = window;
        this.maxRequests = maxRequests;
    }

    public void issue(String mobile, String purpose, boolean deliver) {
        Instant now = Instant.now();
        OtpVerification otp = repository.findByMobileNumberAndPurpose(mobile, purpose).orElse(null);
        if (otp == null) {
            otp = new OtpVerification();
            otp.setMobileNumber(mobile);
            otp.setPurpose(purpose);
            otp.setCreatedAt(now);
            otp.setWindowStartedAt(now);
        } else {
            if (now.isBefore(otp.getLastSentAt().plus(cooldown))) {
                throw rateLimited();
            }
            if (!now.isBefore(otp.getWindowStartedAt().plus(window))) {
                otp.setWindowStartedAt(now);
                otp.setRequestsInWindow(0);
            }
            if (otp.getRequestsInWindow() >= maxRequests) {
                throw rateLimited();
            }
        }
        String code;
        String hash;
        do {
            code = secrets.generateOtp();
            hash = secrets.hashOtp(mobile, purpose, code);
        } while (hash.equals(otp.getOtpHash()));
        otp.setOtpHash(hash);
        otp.setExpiresAt(now.plus(Duration.ofMinutes(5)));
        otp.setConsumed(false);
        otp.setAttempts(0);
        otp.setLastSentAt(now);
        otp.setUpdatedAt(now);
        otp.setRequestsInWindow(otp.getRequestsInWindow() + 1);
        repository.saveAndFlush(otp);
        if (deliver) {
            smsService.sendOtp(mobile, code);
        }
    }

    public void verify(String mobile, String purpose, String code) {
        OtpVerification otp = repository.findByMobileNumberAndPurpose(mobile, purpose)
                .orElseThrow(() -> failure(ErrorCode.OTP_INVALID, "Invalid verification code"));
        if (otp.isConsumed()) {
            throw failure(ErrorCode.OTP_INVALID, "Invalid verification code");
        }
        if (otp.getAttempts() >= 5) {
            throw failure(ErrorCode.OTP_MAX_ATTEMPTS_EXCEEDED, "Maximum verification attempts exceeded");
        }
        if (!Instant.now().isBefore(otp.getExpiresAt())) {
            throw failure(ErrorCode.OTP_EXPIRED, "Verification code expired");
        }
        if (!secrets.otpMatches(otp.getOtpHash(), mobile, purpose, code)) {
            otp.setAttempts(otp.getAttempts() + 1);
            otp.setUpdatedAt(Instant.now());
            if (otp.getAttempts() >= 5) {
                throw failure(ErrorCode.OTP_MAX_ATTEMPTS_EXCEEDED, "Maximum verification attempts exceeded");
            }
            throw failure(ErrorCode.OTP_INVALID, "Invalid verification code");
        }
        otp.setConsumed(true);
        otp.setUpdatedAt(Instant.now());
    }

    private ApiException rateLimited() {
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, ErrorCode.OTP_RESEND_LIMIT_EXCEEDED,
                "Please wait before requesting another verification code");
    }

    private ApiException failure(ErrorCode code, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, message);
    }
}