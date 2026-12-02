package com.moneymanager.auth.service;

import com.moneymanager.auth.dto.AuthDtos.*;
import com.moneymanager.auth.entity.PendingRegistration;
import com.moneymanager.auth.repository.PendingRegistrationRepository;
import com.moneymanager.auth.repository.RefreshTokenRepository;
import com.moneymanager.category.service.DefaultCategoryService;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {
    private final UserRepository users;
    private final PendingRegistrationRepository pendingRegistrations;
    private final RefreshTokenRepository refreshTokens;
    private final DefaultCategoryService defaultCategories;
    private final PhoneNumberService phones;
    private final OtpService otps;
    private final TokenService tokens;
    private final PasswordEncoder passwords;
    private final Duration pendingExpiry;

    public AuthService(UserRepository users, PendingRegistrationRepository pendingRegistrations,
                       RefreshTokenRepository refreshTokens, DefaultCategoryService defaultCategories,
                       PhoneNumberService phones, Optional<OtpService> otps, TokenService tokens, PasswordEncoder passwords,
                       @Value("${app.otp.pending-expiry:30m}") Duration pendingExpiry) {
        if (otps.isPresent() && (pendingExpiry.isNegative() || pendingExpiry.isZero())) {
            throw new IllegalStateException("Pending registration expiry must be positive");
        }
        this.users = users;
        this.pendingRegistrations = pendingRegistrations;
        this.refreshTokens = refreshTokens;
        this.defaultCategories = defaultCategories;
        this.phones = phones;
        this.otps = otps.orElse(null);
        this.tokens = tokens;
        this.passwords = passwords;
        this.pendingExpiry = pendingExpiry;
    }

    @Transactional
    public void registerDirectly(RegisterRequest request) {
        if (otps != null) {
            throw failure(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, "Direct registration is disabled");
        }
        String mobile = phones.normalize(request.mobileNumber());
        validatePassword(request.password(), request.confirmPassword());
        ensureMobileAvailable(mobile);
        createUser(mobile, passwords.encode(request.password()), false);
    }

    @Transactional(noRollbackFor = ApiException.class)
    public void register(RegisterRequest request) {
        requireOtp();
        String mobile = phones.normalize(request.mobileNumber());
        validatePassword(request.password(), request.confirmPassword());
        if (users.existsByMobileNumber(mobile)) {
            throw failure(HttpStatus.CONFLICT, ErrorCode.MOBILE_ALREADY_REGISTERED, "Mobile number already registered");
        }
        PendingRegistration pending = pendingRegistrations.findByMobileNumber(mobile).orElse(null);
        otps.issue(mobile, OtpService.REGISTRATION, true);
        Instant now = Instant.now();
        if (pending == null) {
            pending = new PendingRegistration();
            pending.setMobileNumber(mobile);
            pending.setCreatedAt(now);
        }
        pending.setPasswordHash(passwords.encode(request.password()));
        pending.setExpiresAt(now.plus(pendingExpiry));
        pending.setUpdatedAt(now);
        pendingRegistrations.save(pending);
    }

    @Transactional(noRollbackFor = ApiException.class)
    public void resendRegistrationOtp(String mobileNumber) {
        requireOtp();
        String mobile = phones.normalize(mobileNumber);
        if (users.existsByMobileNumber(mobile)) {
            throw failure(HttpStatus.CONFLICT, ErrorCode.MOBILE_ALREADY_REGISTERED, "Mobile number already registered");
        }
        PendingRegistration pending = pendingRegistrations.findByMobileNumber(mobile)
                .orElseThrow(() -> failure(HttpStatus.BAD_REQUEST, ErrorCode.OTP_INVALID, "Registration not found"));
        if (!Instant.now().isBefore(pending.getExpiresAt())) {
            throw failure(HttpStatus.BAD_REQUEST, ErrorCode.OTP_EXPIRED, "Registration expired");
        }
        otps.issue(mobile, OtpService.REGISTRATION, true);
    }

    @Transactional(noRollbackFor = ApiException.class)
    public void verifyRegistration(VerifyRequest request) {
        requireOtp();
        String mobile = phones.normalize(request.mobileNumber());
        PendingRegistration pending = pendingRegistrations.findByMobileNumber(mobile)
                .orElseThrow(() -> failure(HttpStatus.BAD_REQUEST, ErrorCode.OTP_INVALID, "Invalid verification code"));
        if (!Instant.now().isBefore(pending.getExpiresAt())) {
            throw failure(HttpStatus.BAD_REQUEST, ErrorCode.OTP_EXPIRED, "Registration expired");
        }
        if (users.existsByMobileNumber(mobile)) {
            throw failure(HttpStatus.CONFLICT, ErrorCode.MOBILE_ALREADY_REGISTERED, "Mobile number already registered");
        }
        otps.verify(mobile, OtpService.REGISTRATION, request.otp());
        createUser(mobile, pending.getPasswordHash(), true);
        pendingRegistrations.delete(pending);
    }

    private void createUser(String mobile, String passwordHash, boolean verified) {
        Instant now = Instant.now();
        User user = new User();
        user.setMobileNumber(mobile);
        user.setPasswordHash(passwordHash);
        user.setMobileVerified(verified);
        user.setStatus("ACTIVE");
        user.setCreatedAt(now);
        user.setUpdatedAt(now);
        try {
            users.saveAndFlush(user);
        } catch (DataIntegrityViolationException exception) {
            throw mobileAlreadyRegistered();
        }
        defaultCategories.initializeDefaults(user.getId());
    }

    @Transactional
    public TokenService.IssuedTokens login(LoginRequest request) {
        String mobile = phones.normalize(request.mobileNumber());
        Long userId = users.findIdByMobileNumber(mobile).orElse(null);
        if (userId == null) {
            throw failure(HttpStatus.UNAUTHORIZED, ErrorCode.INVALID_CREDENTIALS, "Invalid credentials");
        }
        User user = users.findByIdForUpdate(userId).orElseThrow();
        if (!passwords.matches(request.password(), user.getPasswordHash())) {
            throw failure(HttpStatus.UNAUTHORIZED, ErrorCode.INVALID_CREDENTIALS, "Invalid credentials");
        }
        if (otps != null && !user.isMobileVerified()) {
            throw failure(HttpStatus.FORBIDDEN, ErrorCode.MOBILE_NOT_VERIFIED, "Mobile number is not verified");
        }
        if (!"ACTIVE".equals(user.getStatus())) {
            throw failure(HttpStatus.FORBIDDEN, ErrorCode.USER_ACCOUNT_INACTIVE, "User account is inactive");
        }
        user.setLastLoginAt(Instant.now());
        return tokens.issue(user);
    }

    @Transactional(noRollbackFor = ApiException.class)
    public void sendPasswordResetOtp(String mobileNumber) {
        requireOtp();
        String mobile = phones.normalize(mobileNumber);
        boolean exists = users.existsByMobileNumber(mobile);
        try {
            otps.issue(mobile, OtpService.PASSWORD_RESET, exists);
        } catch (ApiException exception) {
            if (exception.getCode() != ErrorCode.OTP_RESEND_LIMIT_EXCEEDED) {
                throw exception;
            }
        } catch (SmsDeliveryException exception) {
        }
    }

    @Transactional(noRollbackFor = ApiException.class)
    public void resetPassword(ResetPasswordRequest request) {
        requireOtp();
        String mobile = phones.normalize(request.mobileNumber());
        validatePassword(request.newPassword(), request.confirmPassword());
        Long userId = users.findIdByMobileNumber(mobile).orElse(null);
        User user = userId == null ? null : users.findByIdForUpdate(userId).orElse(null);
        try {
            otps.verify(mobile, OtpService.PASSWORD_RESET, request.otp());
            if (user == null || !user.isMobileVerified()) {
                throw resetFailed();
            }
        } catch (ApiException exception) {
            throw resetFailed();
        }
        user.setPasswordHash(passwords.encode(request.newPassword()));
        user.setUpdatedAt(Instant.now());
        revokeAllSessions(user);
    }

    @Transactional
    public void changePassword(Long userId, ChangePasswordRequest request) {
        validatePassword(request.newPassword(), request.confirmPassword());
        User user = users.findByIdForUpdate(userId).orElseThrow(() ->
                failure(HttpStatus.UNAUTHORIZED, ErrorCode.INVALID_ACCESS_TOKEN, "Invalid access token"));
        if (!passwords.matches(request.currentPassword(), user.getPasswordHash())) {
            throw failure(HttpStatus.UNAUTHORIZED, ErrorCode.INVALID_CREDENTIALS, "Invalid credentials");
        }
        user.setPasswordHash(passwords.encode(request.newPassword()));
        user.setUpdatedAt(Instant.now());
        revokeAllSessions(user);
    }

    @Transactional
    public void logoutAll(Long userId) {
        User user = users.findByIdForUpdate(userId).orElseThrow(() ->
                failure(HttpStatus.UNAUTHORIZED, ErrorCode.INVALID_ACCESS_TOKEN, "Invalid access token"));
        revokeAllSessions(user);
    }

    private void revokeAllSessions(User user) {
        user.setAuthenticationVersion(Math.incrementExact(user.getAuthenticationVersion()));
        refreshTokens.revokeAll(user.getId(), Instant.now());
    }

    private void requireOtp() {
        if (otps == null) {
            throw failure(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, "OTP verification is disabled");
        }
    }

    private void ensureMobileAvailable(String mobile) {
        if (users.existsByMobileNumber(mobile)) {
            throw mobileAlreadyRegistered();
        }
    }

    private ApiException mobileAlreadyRegistered() {
        return failure(HttpStatus.CONFLICT, ErrorCode.MOBILE_ALREADY_REGISTERED, "Mobile number already registered");
    }

    private void validatePassword(String password, String confirmation) {
        if (!password.equals(confirmation)) {
            throw failure(HttpStatus.BAD_REQUEST, ErrorCode.PASSWORD_MISMATCH, "Passwords do not match");
        }
        if (password.length() < 12 || password.getBytes(StandardCharsets.UTF_8).length > 72
                || !password.matches("(?s).*[a-z].*") || !password.matches("(?s).*[A-Z].*")
                || !password.matches("(?s).*[0-9].*")) {
            throw failure(HttpStatus.BAD_REQUEST, ErrorCode.PASSWORD_WEAK,
                    "Password must be at least 12 characters and include uppercase, lowercase, and a digit");
        }
    }

    private ApiException resetFailed() {
        return failure(HttpStatus.BAD_REQUEST, ErrorCode.PASSWORD_RESET_FAILED, "Password reset failed");
    }

    private ApiException failure(HttpStatus status, ErrorCode code, String message) {
        return new ApiException(status, code, message);
    }
}