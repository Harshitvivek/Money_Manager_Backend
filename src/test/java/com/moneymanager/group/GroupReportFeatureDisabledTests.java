package com.moneymanager.group;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moneymanager.security.JwtService;
import com.moneymanager.user.GroupIdentityTestSupport;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = "app.features.group-reports=false")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GroupReportFeatureDisabledTests {
    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwords;
    @Autowired private JwtService jwt;
    private String bearer;

    @BeforeEach
    void setUp() {
        GroupIdentityTestSupport.clean(jdbc);
        User user = GroupIdentityTestSupport.createUser(users, passwords, "+919876540001");
        bearer = "Bearer " + jwt.createAccessToken(user.getId());
    }

    @Test
    void capabilityIsFalseAndReportReadsFailClosed() throws Exception {
        mvc.perform(get("/api/v1/capabilities").header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.groupReports").value(false));
        mvc.perform(get("/api/v1/groups/999/reports/summary")
                        .param("fromDate", "2026-01-01").param("toDate", "2026-01-31")
                        .header("Authorization", bearer))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("FEATURE_DISABLED"));
    }
}
