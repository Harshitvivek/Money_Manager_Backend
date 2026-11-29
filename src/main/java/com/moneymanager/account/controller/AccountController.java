package com.moneymanager.account.controller;

import com.moneymanager.account.dto.AccountRequests.CreateAccount;
import com.moneymanager.account.dto.AccountRequests.UpdateAccount;
import com.moneymanager.account.dto.AccountResponses.*;
import com.moneymanager.account.entity.AccountStatus;
import com.moneymanager.account.service.AccountService;
import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/accounts")
public class AccountController {
    private static final Set<String> SORT_FIELDS = Set.of("id", "name", "accountGroup", "accountType", "status",
            "openingBalance", "createdAt", "updatedAt");
    private final AccountService accounts;

    public AccountController(AccountService accounts) {
        this.accounts = accounts;
    }

    @PostMapping
    public ResponseEntity<ApiResponse<AccountResponse>> create(@AuthenticationPrincipal Long userId,
                                                                 @Valid @RequestBody CreateAccount request,
                                                                 BindingResult result) {
        validate(request, result);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(accounts.create(requireUserId(userId), request)));
    }

    @GetMapping
    public ApiResponse<AccountPage> list(@AuthenticationPrincipal Long userId,
                                         @RequestParam(required = false) String accountGroup,
                                         @RequestParam(required = false) String accountType,
                                         @RequestParam(required = false) String status,
                                         @RequestParam(required = false) String search,
                                         @RequestParam(defaultValue = "0") int page,
                                         @RequestParam(defaultValue = "20") int size,
                                         @RequestParam(defaultValue = "createdAt") String sortBy,
                                         @RequestParam(defaultValue = "desc") String sortDirection) {
        if (page < 0 || size < 1 || size > 100 || !SORT_FIELDS.contains(sortBy)
                || !("asc".equalsIgnoreCase(sortDirection) || "desc".equalsIgnoreCase(sortDirection))
                || (search != null && search.length() > 100)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.BAD_REQUEST, "Invalid account filters or pagination");
        }
        Sort.Direction direction = Sort.Direction.valueOf(sortDirection.toUpperCase(Locale.ROOT));
        Sort sort = Sort.by(direction, sortBy);
        if (!"id".equals(sortBy)) {
            sort = sort.and(Sort.by(direction, "id"));
        }
        Pageable pageable = PageRequest.of(page, size, sort);
        return ApiResponse.success(accounts.list(requireUserId(userId), accountGroup, accountType, status, search, pageable));
    }

    @GetMapping("/{id}")
    public ApiResponse<AccountResponse> get(@AuthenticationPrincipal Long userId, @PathVariable Long id) {
        return ApiResponse.success(accounts.get(requireUserId(userId), id));
    }

    @PutMapping("/{id}")
    public ApiResponse<AccountResponse> update(@AuthenticationPrincipal Long userId, @PathVariable Long id,
                                                @Valid @RequestBody UpdateAccount request, BindingResult result) {
        validate(request, result);
        return ApiResponse.success(accounts.update(requireUserId(userId), id, request));
    }

    @PatchMapping("/{id}/archive")
    public ApiResponse<AccountResponse> archive(@AuthenticationPrincipal Long userId, @PathVariable Long id) {
        return ApiResponse.success(accounts.changeStatus(requireUserId(userId), id, AccountStatus.ARCHIVED));
    }

    @PatchMapping("/{id}/restore")
    public ApiResponse<AccountResponse> restore(@AuthenticationPrincipal Long userId, @PathVariable Long id) {
        return ApiResponse.success(accounts.changeStatus(requireUserId(userId), id, AccountStatus.ACTIVE));
    }

    @GetMapping("/{id}/balance")
    public ApiResponse<BalanceResponse> balance(@AuthenticationPrincipal Long userId, @PathVariable Long id) {
        return ApiResponse.success(accounts.balance(requireUserId(userId), id));
    }

    @GetMapping("/{id}/statement")
    public ApiResponse<StatementResponse> statement(@AuthenticationPrincipal Long userId, @PathVariable Long id) {
        return ApiResponse.success(accounts.statement(requireUserId(userId), id));
    }

    private void validate(UpdateAccount request, BindingResult result) {
        Map<String, String> errors = new LinkedHashMap<>(request.rejectedFields());
        result.getFieldErrors().forEach(error -> errors.putIfAbsent(error.getField(), error.getDefaultMessage()));
        if (!errors.isEmpty()) {
            ErrorCode code = errors.containsKey("openingBalance") ? ErrorCode.INVALID_OPENING_BALANCE : ErrorCode.VALIDATION_ERROR;
            throw new ApiException(HttpStatus.BAD_REQUEST, code, "Request validation failed", errors);
        }
    }

    private Long requireUserId(Long userId) {
        if (userId == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.ACCOUNT_ACCESS_DENIED, "Access denied");
        }
        return userId;
    }
}