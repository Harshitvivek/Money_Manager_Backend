package com.moneymanager.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public final class AuthDtos {
    private AuthDtos() {
    }

    public record RegisterRequest(@NotBlank @Size(max = 40) String mobileNumber,
                                  @NotBlank @Size(max = 100) String password,
                                  @NotBlank @Size(max = 100) String confirmPassword) {}
    public record MobileRequest(@NotBlank @Size(max = 40) String mobileNumber) {}
    public record VerifyRequest(@NotBlank @Size(max = 40) String mobileNumber,
                                @NotBlank @Pattern(regexp = "[0-9]{6}") String otp) {}
    public record LoginRequest(@NotBlank @Size(max = 40) String mobileNumber,
                               @NotBlank @Size(max = 100) String password) {}
    public record ResetPasswordRequest(@NotBlank @Size(max = 40) String mobileNumber,
                                       @NotBlank @Pattern(regexp = "[0-9]{6}") String otp,
                                       @NotBlank @Size(max = 100) String newPassword,
                                       @NotBlank @Size(max = 100) String confirmPassword) {}
    public record ChangePasswordRequest(@NotBlank @Size(max = 100) String currentPassword,
                                        @NotBlank @Size(max = 100) String newPassword,
                                        @NotBlank @Size(max = 100) String confirmPassword) {}
    public record UserProfile(Long id, String mobileNumber, boolean mobileVerified, String status) {}
    public record LoginResponse(String accessToken, String tokenType, long expiresIn, UserProfile user) {}
}