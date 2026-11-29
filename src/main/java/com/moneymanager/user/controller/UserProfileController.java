package com.moneymanager.user.controller;

import com.moneymanager.common.dto.ApiResponse;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.user.dto.UpdateProfileRequest;
import com.moneymanager.user.dto.UserProfileResponse;
import com.moneymanager.user.service.UserProfileService;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/users/me")
public class UserProfileController {
    private final UserProfileService profiles;

    public UserProfileController(UserProfileService profiles) {
        this.profiles = profiles;
    }

    @GetMapping
    public ApiResponse<UserProfileResponse> get(@AuthenticationPrincipal Long userId) {
        return ApiResponse.success(profiles.getProfile(requireUserId(userId)));
    }

    @PutMapping
    public ApiResponse<UserProfileResponse> update(@AuthenticationPrincipal Long userId,
                                                    @Valid @RequestBody UpdateProfileRequest request,
                                                    BindingResult bindingResult) {
        Long authenticatedUserId = requireUserId(userId);
        Map<String, String> errors = new LinkedHashMap<>(request.rejectedFields());
        bindingResult.getFieldErrors().forEach(error -> errors.putIfAbsent(error.getField(), error.getDefaultMessage()));
        if (!errors.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_PROFILE_DATA,
                    "Invalid profile data", errors);
        }
        return ApiResponse.success(profiles.updateProfile(authenticatedUserId, request.getDisplayName()));
    }

    private Long requireUserId(Long userId) {
        if (userId == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.ACCESS_DENIED, "Access denied");
        }
        return userId;
    }
}