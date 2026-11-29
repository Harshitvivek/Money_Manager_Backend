package com.moneymanager.common.dto;

import java.time.Instant;
import java.util.Map;

public record ApiErrorResponse(boolean success, String message, String errorCode,
                               Map<String, String> errors, Instant timestamp) {
    public static ApiErrorResponse of(String message, String errorCode, Map<String, String> errors) {
        return new ApiErrorResponse(false, message, errorCode, errors, Instant.now());
    }
}