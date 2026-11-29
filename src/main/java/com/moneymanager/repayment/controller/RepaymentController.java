package com.moneymanager.repayment.controller;

import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.repayment.dto.RepaymentRequest;
import com.moneymanager.repayment.dto.RepaymentResponses.*;
import com.moneymanager.repayment.service.RepaymentService;
import com.moneymanager.transaction.service.TransactionService;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class RepaymentController {
    private final TransactionService transactions;
    private final RepaymentService repayments;

    public RepaymentController(TransactionService transactions, RepaymentService repayments) {
        this.transactions = transactions;
        this.repayments = repayments;
    }

    @PostMapping("/repayments")
    public ResponseEntity<ApiResponse<RepaymentResponse>> create(@AuthenticationPrincipal Long userId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody RepaymentRequest request, BindingResult result) {
        Map<String, String> errors = new LinkedHashMap<>(request.rejectedFields());
        result.getFieldErrors().forEach(error -> errors.putIfAbsent(error.getField(), error.getDefaultMessage()));
        if (!errors.isEmpty()) {
            ErrorCode code = errors.containsKey("amount") ? ErrorCode.REPAYMENT_AMOUNT_INVALID : ErrorCode.VALIDATION_ERROR;
            throw new ApiException(HttpStatus.BAD_REQUEST, code, "Request validation failed", errors);
        }
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(transactions.postRepayment(requireUserId(userId), key, request)));
    }

    @GetMapping("/repayments")
    public ApiResponse<RepaymentPage> list(@AuthenticationPrincipal Long userId,
                                            @RequestParam(defaultValue = "0") int page,
                                            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(repayments.list(requireUserId(userId), null, repaymentPage(page, size)));
    }

    @GetMapping("/repayments/{id}")
    public ApiResponse<RepaymentResponse> get(@AuthenticationPrincipal Long userId, @PathVariable Long id) {
        return ApiResponse.success(repayments.get(requireUserId(userId), id));
    }

    @GetMapping("/transactions/{transactionId}/repayments")
    public ApiResponse<RepaymentPage> forTransaction(@AuthenticationPrincipal Long userId, @PathVariable Long transactionId,
                                                      @RequestParam(defaultValue = "0") int page,
                                                      @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(repayments.list(requireUserId(userId), transactionId, repaymentPage(page, size)));
    }

    @GetMapping("/repayments/outstanding")
    public ApiResponse<OutstandingPage> outstanding(@AuthenticationPrincipal Long userId,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) Long personAccountId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dueDate,
            @RequestParam(required = false) Boolean overdue,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(repayments.outstanding(requireUserId(userId), type, personAccountId, status,
                dueDate, overdue, outstandingPage(page, size)));
    }

    private Pageable repaymentPage(int page, int size) {
        validatePage(page, size);
        return PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "transactionDate", "id"));
    }

    private Pageable outstandingPage(int page, int size) {
        validatePage(page, size);
        return PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "transactionDate", "id"));
    }

    private void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > 100)
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "Invalid repayment pagination");
    }

    private Long requireUserId(Long userId) {
        if (userId == null)
            throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.REPAYMENT_ACCESS_DENIED, "Access denied");
        return userId;
    }
}