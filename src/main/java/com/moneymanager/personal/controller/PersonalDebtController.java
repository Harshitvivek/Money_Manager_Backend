package com.moneymanager.personal.controller;

import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.personal.dto.PersonalDebtPaymentRequest;
import com.moneymanager.personal.dto.PersonalDebtResponses.PersonalDebtDetail;
import com.moneymanager.personal.dto.PersonalDebtResponses.PersonalDebtPage;
import com.moneymanager.personal.dto.PersonalDebtResponses.PersonalDebt;
import com.moneymanager.personal.dto.PersonalDebtResponses.DebtEventPage;
import com.moneymanager.personal.service.PersonalDebtService;
import com.moneymanager.transaction.service.FinancialIdempotencyStore.StoredResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/personal-debts")
public class PersonalDebtController {
    private final PersonalDebtService debts;

    public PersonalDebtController(PersonalDebtService debts) {
        this.debts = debts;
    }

    @GetMapping
    public ApiResponse<PersonalDebtPage> list(@AuthenticationPrincipal Long userId,
            @RequestParam(required = false) Long personAccountId, @RequestParam(required = false) String status,
            @RequestParam(required = false) String originKind, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(debts.list(requireUserId(userId), personAccountId, status, originKind, page, size));
    }

    @GetMapping("/{debtRef}")
    public ApiResponse<PersonalDebtDetail> get(@AuthenticationPrincipal Long userId, @PathVariable String debtRef) {
        return ApiResponse.success(debts.get(requireUserId(userId), debtRef));
    }

    @GetMapping("/{debtRef}/summary")
    public ApiResponse<PersonalDebt> summary(@AuthenticationPrincipal Long userId, @PathVariable String debtRef) {
        return ApiResponse.success(debts.summary(requireUserId(userId), debtRef));
    }

    @GetMapping("/{debtRef}/history")
    public ApiResponse<DebtEventPage> history(@AuthenticationPrincipal Long userId, @PathVariable String debtRef,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(debts.history(requireUserId(userId), debtRef, page, size));
    }

    /** Returns the stored envelope verbatim so the first response and every replay are byte-identical. */
    @PostMapping(value = "/{debtRef}/payments", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> pay(@AuthenticationPrincipal Long userId, @PathVariable String debtRef,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody PersonalDebtPaymentRequest request) {
        StoredResponse stored = debts.pay(requireUserId(userId), key, debtRef, request);
        return ResponseEntity.status(stored.status()).contentType(MediaType.APPLICATION_JSON).body(stored.body());
    }

    private Long requireUserId(Long userId) {
        if (userId == null) throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.TRANSACTION_ACCESS_DENIED, "Access denied");
        return userId;
    }
}
