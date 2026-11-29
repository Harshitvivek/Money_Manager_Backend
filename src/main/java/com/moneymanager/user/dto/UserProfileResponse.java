package com.moneymanager.user.dto;

import java.time.Instant;

public record UserProfileResponse(Long id, String mobileNumber, boolean mobileVerified, String status,
                                  Instant createdAt, Instant lastLoginAt, String displayName) {
}