package com.moneymanager.user;

import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

/** Shared cleanup/user helpers for test classes outside this package. */
public final class GroupIdentityTestSupport {
    private GroupIdentityTestSupport() {}

    public static void clean(JdbcTemplate jdbc) {
        GroupIdentityTests.clean(jdbc);
    }

    public static User createUser(UserRepository users, PasswordEncoder passwords, String mobileNumber) {
        return GroupIdentityTests.createUser(users, passwords, mobileNumber);
    }
}
