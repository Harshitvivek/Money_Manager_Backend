package com.moneymanager.transaction.controller;

import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.transaction.service.FinancialIdempotencyStore;
import com.moneymanager.transaction.service.FinancialIdempotencyStore.RecoveryResult;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/financial-write-recovery")
public class FinancialRecoveryController {
    private final FinancialIdempotencyStore idempotency;

    public FinancialRecoveryController(FinancialIdempotencyStore idempotency) {
        this.idempotency = idempotency;
    }

    @PostMapping("/resolve")
    public ApiResponse<RecoveryResult> resolve(@AuthenticationPrincipal Long userId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return ApiResponse.success(idempotency.resolve(userId, key));
    }
}
