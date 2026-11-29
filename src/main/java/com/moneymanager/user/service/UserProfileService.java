package com.moneymanager.user.service;

import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.user.dto.UserProfileResponse;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserProfileService {
    private static final Logger log = LoggerFactory.getLogger(UserProfileService.class);
    private final UserRepository users;

    public UserProfileService(UserRepository users) {
        this.users = users;
    }

    @Transactional(readOnly = true)
    public UserProfileResponse getProfile(Long userId) {
        return profile(findUser(userId));
    }

    @Transactional
    public UserProfileResponse updateProfile(Long userId, String displayName) {
        try {
            if (users.updateDisplayName(userId, displayName.strip(), Instant.now()) == 0) {
                throw new ApiException(HttpStatus.NOT_FOUND, ErrorCode.USER_NOT_FOUND, "User not found");
            }
            return profile(findUser(userId));
        } catch (DataAccessException exception) {
            com.moneymanager.common.exception.ExceptionDiagnostics.logFailure(log, "Unable to update user profile", exception);
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, ErrorCode.PROFILE_UPDATE_FAILED,
                    "Unable to update profile");
        }
    }

    private User findUser(Long userId) {
        return users.findById(userId).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, ErrorCode.USER_NOT_FOUND, "User not found"));
    }

    private UserProfileResponse profile(User user) {
        return new UserProfileResponse(user.getId(), user.getMobileNumber(), user.isMobileVerified(),
                user.getStatus(), user.getCreatedAt(), user.getLastLoginAt(), user.getDisplayName());
    }
}