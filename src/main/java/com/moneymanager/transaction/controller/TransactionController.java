package com.moneymanager.transaction.controller;

import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.transaction.dto.TransactionRequest;
import com.moneymanager.transaction.dto.TransactionResponses.TransactionPage;
import com.moneymanager.transaction.dto.TransactionResponses.TransactionResponse;
import com.moneymanager.transaction.service.FinancialContractGuard;
import com.moneymanager.transaction.service.TransactionService;
import jakarta.validation.Valid;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
@RequestMapping("/api/v1/transactions")
public class TransactionController {
    private static final Set<String> SORT_FIELDS = Set.of("id", "type", "amount", "transactionDate", "status", "createdAt", "updatedAt");
    private final TransactionService transactions;
    private final FinancialContractGuard contractGuard;

    public TransactionController(TransactionService transactions, FinancialContractGuard contractGuard) {
        this.transactions = transactions;
        this.contractGuard = contractGuard;
    }

    @PostMapping
    public ResponseEntity<ApiResponse<TransactionResponse>> create(@AuthenticationPrincipal Long userId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody TransactionRequest request, BindingResult result) {
        validate(request, result);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(transactions.create(requireUserId(userId), key, request)));
    }

    @PutMapping("/{id}")
    public ApiResponse<TransactionResponse> update(@AuthenticationPrincipal Long userId, @PathVariable Long id,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody TransactionRequest request, BindingResult result) {
        validate(request, result);
        return ApiResponse.success(transactions.update(requireUserId(userId), id, key, request));
    }

    @PostMapping("/{id}/reverse")
    public ApiResponse<TransactionResponse> reverse(@AuthenticationPrincipal Long userId, @PathVariable Long id,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return ApiResponse.success(transactions.reverse(requireUserId(userId), id, key));
    }

    @GetMapping("/{id}")
    public ApiResponse<TransactionResponse> get(@AuthenticationPrincipal Long userId, @PathVariable Long id,
            @RequestHeader(value = FinancialContractGuard.HEADER, required = false) String contract) {
        Long owner = requireUserId(userId);
        contractGuard.requireReadable(owner, contract);
        TransactionResponse response = transactions.get(owner, id);
        contractGuard.requireReadable(contract, List.of(response.type()));
        return ApiResponse.success(response);
    }

    @GetMapping("/recent")
    public ApiResponse<TransactionPage> recent(@AuthenticationPrincipal Long userId,
                                                @RequestParam(defaultValue = "10") int size,
            @RequestHeader(value = FinancialContractGuard.HEADER, required = false) String contract) {
        Pageable pageable = pageable(0, size, "transactionDate", "desc");
        Long owner = requireUserId(userId);
        contractGuard.requireReadable(owner, contract);
        return ApiResponse.success(checked(contract, transactions.list(owner, null, null, null, null, null,
                null, null, null, pageable)));
    }

    @GetMapping
    public ApiResponse<TransactionPage> list(@AuthenticationPrincipal Long userId,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) Long accountId,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
            @RequestParam(required = false) BigDecimal minAmount,
            @RequestParam(required = false) BigDecimal maxAmount,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "transactionDate") String sortBy,
            @RequestParam(defaultValue = "desc") String sortDirection,
            @RequestHeader(value = FinancialContractGuard.HEADER, required = false) String contract) {
        if (search != null && search.length() > 200) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "Invalid transaction filters");
        }
        Long owner = requireUserId(userId);
        contractGuard.requireReadable(owner, contract);
        return ApiResponse.success(checked(contract, transactions.list(owner, type, accountId, categoryId, fromDate, toDate,
                minAmount, maxAmount, search, pageable(page, size, sortBy, sortDirection))));
    }

    private TransactionPage checked(String contract, TransactionPage page) {
        contractGuard.requireReadable(contract, page.items().stream().map(TransactionResponse::type).toList());
        return page;
    }

    private Pageable pageable(int page, int size, String sortBy, String sortDirection) {
        if (page < 0 || size < 1 || size > 100 || !SORT_FIELDS.contains(sortBy)
                || !("asc".equalsIgnoreCase(sortDirection) || "desc".equalsIgnoreCase(sortDirection))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "Invalid transaction pagination");
        }
        Sort.Direction direction = Sort.Direction.valueOf(sortDirection.toUpperCase(Locale.ROOT));
        Sort sort = Sort.by(direction, sortBy);
        if (!"id".equals(sortBy)) sort = sort.and(Sort.by(direction, "id"));
        return PageRequest.of(page, size, sort);
    }

    private void validate(TransactionRequest request, BindingResult result) {
        Map<String, String> errors = new LinkedHashMap<>(request.rejectedFields());
        result.getFieldErrors().forEach(error -> errors.putIfAbsent(error.getField(), error.getDefaultMessage()));
        if (!errors.isEmpty()) {
            ErrorCode code = errors.containsKey("amount") ? ErrorCode.INVALID_TRANSACTION_AMOUNT : ErrorCode.VALIDATION_ERROR;
            throw new ApiException(HttpStatus.BAD_REQUEST, code, "Request validation failed", errors);
        }
    }

    private Long requireUserId(Long userId) {
        if (userId == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.TRANSACTION_ACCESS_DENIED, "Access denied");
        }
        return userId;
    }
}