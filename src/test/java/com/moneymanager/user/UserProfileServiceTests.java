package com.moneymanager.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.user.repository.UserRepository;
import com.moneymanager.user.service.UserProfileService;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

class UserProfileServiceTests {
    private final UserRepository users = mock(UserRepository.class);
    private final UserProfileService service = new UserProfileService(users);

    @Test
    void missingUsersHaveSpecificErrorCode() {
        when(users.findById(1L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getProfile(1L)).isInstanceOfSatisfying(ApiException.class,
                exception -> assertThat(exception.getCode()).isEqualTo(ErrorCode.USER_NOT_FOUND));
        when(users.updateDisplayName(eq(1L), eq("Alice"), any())).thenReturn(0);
        assertThatThrownBy(() -> service.updateProfile(1L, "Alice")).isInstanceOfSatisfying(ApiException.class,
                exception -> assertThat(exception.getCode()).isEqualTo(ErrorCode.USER_NOT_FOUND));
    }

    @Test
    void databaseUpdateFailuresAreSanitized() {
        when(users.updateDisplayName(eq(1L), eq("Alice"), any()))
                .thenThrow(new DataAccessResourceFailureException("Sensitive database detail"));
        assertThatThrownBy(() -> service.updateProfile(1L, "Alice")).isInstanceOfSatisfying(ApiException.class, exception -> {
            assertThat(exception.getCode()).isEqualTo(ErrorCode.PROFILE_UPDATE_FAILED);
            assertThat(exception.getMessage()).isEqualTo("Unable to update profile");
        });
    }
}