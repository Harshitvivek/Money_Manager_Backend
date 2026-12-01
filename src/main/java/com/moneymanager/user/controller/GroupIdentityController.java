package com.moneymanager.user.controller;

import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.transaction.service.FinancialIdempotencyStore.StoredResponse;
import com.moneymanager.user.dto.GroupIdentityDtos.ActivateRequest;
import com.moneymanager.user.dto.GroupIdentityDtos.GroupIdentityResponse;
import com.moneymanager.user.dto.GroupIdentityDtos.GroupUserResponse;
import com.moneymanager.user.dto.GroupIdentityDtos.LookupRequest;
import com.moneymanager.user.service.GroupIdentityService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class GroupIdentityController {
    private final GroupIdentityService identities;

    public GroupIdentityController(GroupIdentityService identities) {
        this.identities = identities;
    }

    @GetMapping("/users/me/group-identity")
    public ApiResponse<GroupIdentityResponse> get(@AuthenticationPrincipal Long userId) {
        return ApiResponse.success(identities.get(requireUserId(userId)));
    }

    /** {@code 201} on first activation, {@code 200} for a same-name retry; a keyed retry replays the stored response. */
    @PostMapping(value = "/users/me/group-identity", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> activate(@AuthenticationPrincipal Long userId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody ActivateRequest request) {
        StoredResponse stored = identities.activate(requireUserId(userId), key, request);
        return ResponseEntity.status(stored.status()).contentType(MediaType.APPLICATION_JSON).body(stored.body());
    }

    @PostMapping("/group-users/lookup")
    public ApiResponse<GroupUserResponse> lookup(@AuthenticationPrincipal Long userId, @RequestBody LookupRequest request) {
        return ApiResponse.success(identities.lookup(requireUserId(userId), request));
    }

    private Long requireUserId(Long userId) {
        if (userId == null) throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.ACCESS_DENIED, "Access denied");
        return userId;
    }
}
