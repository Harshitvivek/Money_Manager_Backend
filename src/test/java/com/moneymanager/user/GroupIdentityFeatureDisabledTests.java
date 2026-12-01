package com.moneymanager.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moneymanager.security.JwtService;
import com.moneymanager.user.repository.UserRepository;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = "app.features.group-identity=false")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GroupIdentityFeatureDisabledTests {
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwords;
    @Autowired private JwtService jwt;
    private String bearer;

    @BeforeEach
    void setUp() {
        GroupIdentityTests.clean(jdbc);
        bearer = "Bearer " + jwt.createAccessToken(GroupIdentityTests.createUser(users, passwords, "+919876543230").getId());
    }

    @AfterEach
    void cleanUp() {
        GroupIdentityTests.clean(jdbc);
    }

    @Test
    void disabledGateBlocksActivationAndLookupButKeepsReadsAndProfile() throws Exception {
        mvc.perform(post(GroupIdentityTests.IDENTITY).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("username", "alice"))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("FEATURE_DISABLED"));
        mvc.perform(post(GroupIdentityTests.LOOKUP).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("kind", "USERNAME", "value", "alice"))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("FEATURE_DISABLED"));
        mvc.perform(get(GroupIdentityTests.IDENTITY).header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.activated").value(false));
        mvc.perform(get("/api/v1/users/me").header("Authorization", bearer)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/capabilities").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.groupIdentity").value(false))
                .andExpect(jsonPath("$.data.groupFinancials").value(false))
                .andExpect(jsonPath("$.data.groupMembership").value(false));
        // Membership depends on activated identities, so it is unavailable whenever identity is disabled.
        mvc.perform(post("/api/v1/groups").header("Authorization", bearer).header("Idempotency-Key", "disabled-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("name", "Trip", "type", "SHARED_EXPENSES", "currency", "INR"))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("FEATURE_DISABLED"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM group_identities", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM group_identity_rate_limits", Integer.class)).isZero();
    }
}
