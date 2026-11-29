package com.moneymanager.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moneymanager.security.JwtService;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.Map;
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
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class UserProfileTests {
    private static final String PATH = "/api/v1/users/me";
    private static final String PASSWORD = "StrongPassword123";
    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwords;
    @Autowired private JwtService jwt;
    @Autowired private ObjectMapper mapper;
    private User firstUser;
    private User secondUser;
    private String bearer;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM categories");
        jdbc.update("DELETE FROM refresh_tokens");
        jdbc.update("DELETE FROM pending_registrations");
        jdbc.update("DELETE FROM otp_verifications");
        jdbc.update("DELETE FROM users");
        firstUser = createUser("+919876543210");
        secondUser = createUser("+919876543211");
        bearer = "Bearer " + jwt.createAccessToken(firstUser.getId());
    }

    @Test
    void retrievesOnlyTheAuthenticatedProfileWithoutSensitiveFields() throws Exception {
        MvcResult result = mvc.perform(get(PATH).param("userId", secondUser.getId().toString())
                        .header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.id").value(firstUser.getId()))
                .andExpect(jsonPath("$.data.mobileNumber").value(firstUser.getMobileNumber()))
                .andExpect(jsonPath("$.data.mobileVerified").value(true))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.createdAt").isNotEmpty())
                .andExpect(jsonPath("$.data.lastLoginAt", nullValue()))
                .andExpect(jsonPath("$.data.displayName", nullValue()))
                .andReturn();
        assertThat(result.getResponse().getContentAsString())
                .doesNotContain("password", "otp", "refreshToken");
    }

    @Test
    void updatesOnlyTheAuthenticatedUsersDisplayName() throws Exception {
        mvc.perform(put(PATH).param("userId", secondUser.getId().toString())
                        .header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"  Alice Smith  \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(firstUser.getId()))
                .andExpect(jsonPath("$.data.displayName").value("Alice Smith"));
        assertThat(users.findById(firstUser.getId()).orElseThrow().getDisplayName()).isEqualTo("Alice Smith");
        assertThat(users.findById(secondUser.getId()).orElseThrow().getDisplayName()).isNull();
    }

    @Test
    void invalidProfileDataHasFieldSpecificErrors() throws Exception {
        mvc.perform(put(PATH).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_PROFILE_DATA"))
                .andExpect(jsonPath("$.errors.displayName").isNotEmpty());
        mvc.perform(put(PATH).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("displayName", "a".repeat(101)))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.displayName").isNotEmpty());
        mvc.perform(put(PATH).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"Invalid\\nName\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.displayName").isNotEmpty());
        mvc.perform(put(PATH).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":123}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_PROFILE_DATA"))
                .andExpect(jsonPath("$.errors.displayName").value("Display name must be a string"));
        assertThat(users.findById(firstUser.getId()).orElseThrow().getDisplayName()).isNull();
    }

    @Test
    void rejectsProtectedAndUnknownFieldsWithoutApplyingAnyUpdate() throws Exception {
        String content = mapper.writeValueAsString(Map.ofEntries(
                Map.entry("displayName", "Changed"), Map.entry("id", secondUser.getId()),
                Map.entry("userId", secondUser.getId()), Map.entry("mobileNumber", secondUser.getMobileNumber()),
                Map.entry("mobileVerified", false), Map.entry("passwordHash", "attacker"),
                Map.entry("status", "INACTIVE"), Map.entry("roles", "ADMIN"),
                Map.entry("refreshToken", "attacker"), Map.entry("futureField", "attacker")));
        mvc.perform(put(PATH).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON).content(content))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_PROFILE_DATA"))
                .andExpect(jsonPath("$.errors.id").value("Field is not editable"))
                .andExpect(jsonPath("$.errors.userId").value("Field is not editable"))
                .andExpect(jsonPath("$.errors.mobileVerified").value("Field is not editable"))
                .andExpect(jsonPath("$.errors.passwordHash").value("Field is not editable"))
                .andExpect(jsonPath("$.errors.status").value("Field is not editable"))
                .andExpect(jsonPath("$.errors.roles").value("Field is not editable"))
                .andExpect(jsonPath("$.errors.refreshToken").value("Field is not editable"))
                .andExpect(jsonPath("$.errors.futureField").value("Field is not editable"));
        User unchanged = users.findById(firstUser.getId()).orElseThrow();
        assertThat(unchanged.getDisplayName()).isNull();
        assertThat(unchanged.getMobileNumber()).isEqualTo(firstUser.getMobileNumber());
        assertThat(unchanged.isMobileVerified()).isTrue();
        assertThat(unchanged.getPasswordHash()).isEqualTo(firstUser.getPasswordHash());
        assertThat(unchanged.getStatus()).isEqualTo("ACTIVE");
        assertThat(users.findById(secondUser.getId()).orElseThrow().getDisplayName()).isNull();
    }

    @Test
    void profileEndpointsRequireAuthentication() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mvc.perform(put(PATH).contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"Alice\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(PATH).header("Authorization", "Bearer invalid"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.errorCode").value("INVALID_ACCESS_TOKEN"));
    }

    @Test
    void onlySuccessfulLoginUpdatesLastLogin() throws Exception {
        MvcResult csrfResult = mvc.perform(get("/api/v1/auth/csrf")).andExpect(status().isOk()).andReturn();
        Cookie csrfCookie = csrfResult.getResponse().getCookie("__Host-XSRF-TOKEN");
        String csrfToken = mapper.readTree(csrfResult.getResponse().getContentAsString()).path("data").path("token").asText();
        assertThat(csrfCookie).isNotNull();
        mvc.perform(post("/api/v1/auth/login").cookie(csrfCookie).header("X-CSRF-TOKEN", csrfToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("mobileNumber", firstUser.getMobileNumber(), "password", "WrongPassword123"))))
                .andExpect(status().isUnauthorized());
        assertThat(users.findById(firstUser.getId()).orElseThrow().getLastLoginAt()).isNull();
        Instant before = Instant.now().minusSeconds(1);
        mvc.perform(post("/api/v1/auth/login").cookie(csrfCookie).header("X-CSRF-TOKEN", csrfToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("mobileNumber", firstUser.getMobileNumber(), "password", PASSWORD))))
                .andExpect(status().isOk());
        assertThat(users.findById(firstUser.getId()).orElseThrow().getLastLoginAt()).isAfter(before);
        mvc.perform(get(PATH).header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.lastLoginAt").isNotEmpty());
    }

    private User createUser(String mobileNumber) {
        User user = new User();
        user.setMobileNumber(mobileNumber);
        user.setPasswordHash(passwords.encode(PASSWORD));
        user.setMobileVerified(true);
        user.setStatus("ACTIVE");
        user.setCreatedAt(Instant.now());
        user.setUpdatedAt(Instant.now());
        return users.saveAndFlush(user);
    }
}