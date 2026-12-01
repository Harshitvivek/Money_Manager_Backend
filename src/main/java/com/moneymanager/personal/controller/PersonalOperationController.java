package com.moneymanager.personal.controller;

import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.personal.dto.PersonalOperationChangeRequest;
import com.moneymanager.personal.dto.PersonalOperationRequest;
import com.moneymanager.personal.dto.PersonalOperationResponses.OperationPreview;
import com.moneymanager.personal.dto.PersonalOperationResponses.PersonalOperationResponse;
import com.moneymanager.personal.dto.PersonalOperationResponses.RevisionResponse;
import com.moneymanager.personal.service.PersonalOperationService;
import com.moneymanager.transaction.service.FinancialIdempotencyStore.StoredResponse;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/personal-expense-operations")
public class PersonalOperationController {
    private final PersonalOperationService operations;

    public PersonalOperationController(PersonalOperationService operations) {
        this.operations = operations;
    }

    /** Returns the stored envelope verbatim so the first response and every replay are byte-identical. */
    @PostMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> create(@AuthenticationPrincipal Long userId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody PersonalOperationRequest request) {
        StoredResponse stored = operations.create(requireUserId(userId), key, request);
        return ResponseEntity.status(stored.status()).contentType(MediaType.APPLICATION_JSON).body(stored.body());
    }

    /** Read-only: validates and computes the effects of a create request; needs no Idempotency-Key and writes nothing. */
    @PostMapping("/preview")
    public ApiResponse<OperationPreview> previewCreate(@AuthenticationPrincipal Long userId,
            @RequestBody PersonalOperationRequest request) {
        return ApiResponse.success(operations.previewCreate(requireUserId(userId), request));
    }

    @PostMapping("/{operationId}/corrections/preview")
    public ApiResponse<OperationPreview> previewCorrection(@AuthenticationPrincipal Long userId,
            @PathVariable Long operationId, @RequestBody PersonalOperationChangeRequest request) {
        return ApiResponse.success(operations.previewCorrection(requireUserId(userId), operationId, request));
    }

    @PostMapping("/{operationId}/reverse/preview")
    public ApiResponse<OperationPreview> previewReversal(@AuthenticationPrincipal Long userId,
            @PathVariable Long operationId, @RequestBody PersonalOperationChangeRequest request) {
        return ApiResponse.success(operations.previewReversal(requireUserId(userId), operationId, request));
    }

    @GetMapping("/{operationId}")
    public ApiResponse<PersonalOperationResponse> get(@AuthenticationPrincipal Long userId, @PathVariable Long operationId) {
        return ApiResponse.success(operations.get(requireUserId(userId), operationId));
    }

    @GetMapping("/{operationId}/revisions")
    public ApiResponse<List<RevisionResponse>> revisions(@AuthenticationPrincipal Long userId, @PathVariable Long operationId) {
        return ApiResponse.success(operations.revisions(requireUserId(userId), operationId));
    }

    @PostMapping(value = "/{operationId}/corrections", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> correct(@AuthenticationPrincipal Long userId, @PathVariable Long operationId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody PersonalOperationChangeRequest request) {
        StoredResponse stored = operations.correct(requireUserId(userId), key, operationId, request);
        return ResponseEntity.status(stored.status()).contentType(MediaType.APPLICATION_JSON).body(stored.body());
    }

    @PostMapping(value = "/{operationId}/reverse", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> reverse(@AuthenticationPrincipal Long userId, @PathVariable Long operationId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody PersonalOperationChangeRequest request) {
        StoredResponse stored = operations.reverse(requireUserId(userId), key, operationId, request);
        return ResponseEntity.status(stored.status()).contentType(MediaType.APPLICATION_JSON).body(stored.body());
    }

    private Long requireUserId(Long userId) {
        if (userId == null) throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.TRANSACTION_ACCESS_DENIED, "Access denied");
        return userId;
    }
}
