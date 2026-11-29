package com.moneymanager.auth.controller;

import com.moneymanager.auth.dto.AuthDtos.*;
import com.moneymanager.auth.service.AuthService;
import com.moneymanager.auth.service.TokenService;
import com.moneymanager.common.dto.ApiResponse;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    private static final String REFRESH_COOKIE = "__Host-refresh";
    private final AuthService auth;
    private final TokenService tokens;

    public AuthController(AuthService auth, TokenService tokens) {
        this.auth = auth;
        this.tokens = tokens;
    }

    @GetMapping("/csrf")
    public ApiResponse<Map<String, String>> csrf(CsrfToken csrfToken) {
        return ApiResponse.success(Map.of("token", csrfToken.getToken(), "headerName", csrfToken.getHeaderName()));
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Void> registerDirectly(@Valid @RequestBody RegisterRequest request) {
        auth.registerDirectly(request);
        return ApiResponse.success(null);
    }

    @PostMapping("/register/send-otp")
    public ApiResponse<Void> register(@Valid @RequestBody RegisterRequest request) {
        auth.register(request);
        return ApiResponse.success(null);
    }

    @PostMapping("/register/resend-otp")
    public ApiResponse<Void> resend(@Valid @RequestBody MobileRequest request) {
        auth.resendRegistrationOtp(request.mobileNumber());
        return ApiResponse.success(null);
    }

    @PostMapping("/register/verify-otp")
    public ApiResponse<Void> verify(@Valid @RequestBody VerifyRequest request) {
        auth.verifyRegistration(request);
        return ApiResponse.success(null);
    }

    @PostMapping("/login")
    public ApiResponse<LoginResponse> login(@Valid @RequestBody LoginRequest request, HttpServletResponse response) {
        return issue(auth.login(request), response);
    }

    @PostMapping("/refresh")
    public ApiResponse<LoginResponse> refresh(@CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken,
                                               HttpServletResponse response) {
        return issue(tokens.rotate(refreshToken), response);
    }

    @PostMapping("/logout")
    public ApiResponse<Void> logout(@CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken,
                                    HttpServletResponse response) {
        tokens.logout(refreshToken);
        clearCookie(response);
        return ApiResponse.success(null);
    }

    @PostMapping("/logout-all")
    public ApiResponse<Void> logoutAll(@AuthenticationPrincipal Long userId, HttpServletResponse response) {
        auth.logoutAll(userId);
        clearCookie(response);
        return ApiResponse.success(null);
    }

    @PostMapping("/forgot-password/send-otp")
    public ApiResponse<Void> forgot(@Valid @RequestBody MobileRequest request) {
        auth.sendPasswordResetOtp(request.mobileNumber());
        return ApiResponse.success(null);
    }

    @PostMapping("/forgot-password/reset")
    public ApiResponse<Void> reset(@Valid @RequestBody ResetPasswordRequest request) {
        auth.resetPassword(request);
        return ApiResponse.success(null);
    }

    @PostMapping("/change-password")
    public ApiResponse<Void> change(@AuthenticationPrincipal Long userId,
                                    @Valid @RequestBody ChangePasswordRequest request) {
        auth.changePassword(userId, request);
        return ApiResponse.success(null);
    }

    private ApiResponse<LoginResponse> issue(TokenService.IssuedTokens issued, HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(issued.refreshToken(), tokens.refreshExpiry().getSeconds()));
        return ApiResponse.success(issued.response());
    }

    private void clearCookie(HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookie("", 0));
    }

    private String cookie(String value, long maxAge) {
        return ResponseCookie.from(REFRESH_COOKIE, value).httpOnly(true).secure(true).sameSite("None")
                .path("/").maxAge(maxAge).build().toString();
    }
}