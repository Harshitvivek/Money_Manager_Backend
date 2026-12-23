package com.moneymanager.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moneymanager.auth.service.SmsDeliveryException;
import com.moneymanager.auth.service.SmsService;
import com.moneymanager.auth.service.AuthService;
import com.moneymanager.auth.service.TokenService;
import com.moneymanager.auth.dto.AuthDtos.ChangePasswordRequest;
import com.moneymanager.auth.dto.AuthDtos.LoginRequest;
import com.moneymanager.auth.dto.AuthDtos.ResetPasswordRequest;
import com.moneymanager.user.repository.UserRepository;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.Date;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {"app.otp.enabled=true", "app.otp.resend-cooldown=0s", "app.otp.max-requests=3",
        "JWT_ACCESS_TOKEN_EXPIRY=37m", "JWT_REFRESH_TOKEN_EXPIRY=9d"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(AuthenticationTests.SmsTestConfig.class)
class AuthenticationTests {
    private static final String MOBILE = "+919876543210";
    private static final String PASSWORD = "StrongPassword123";
    private static final String NEW_PASSWORD = "AnotherPassword123";
    private static final String BASE = "/api/v1/auth";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PasswordEncoder passwords;
    @Autowired private TestSmsService sms;
    @Autowired private AuthService auth;
    @Autowired private TokenService tokens;
    @Autowired private UserRepository users;
    @Autowired private TransactionTemplate transactions;
    @Value("${app.jwt.secret}") private String jwtSecret;

    @BeforeEach
    void cleanDatabase() {
        jdbc.update("DELETE FROM categories");
        jdbc.update("DELETE FROM refresh_tokens");
        jdbc.update("DELETE FROM pending_registrations");
        jdbc.update("DELETE FROM otp_verifications");
        jdbc.update("DELETE FROM users");
        sms.codes.clear();
        sms.fail = false;
    }

    @Test
    void registrationCreatesVerifiedUserAndDefaultsOnlyAfterVerification() throws Exception {
        sendRegistration();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users", Integer.class)).isZero();
        String hash = jdbc.queryForObject("SELECT password_hash FROM pending_registrations", String.class);
        assertThat(hash).isNotEqualTo(PASSWORD);
        assertThat(passwords.matches(PASSWORD, hash)).isTrue();
        String otp = sms.codes.get(MOBILE);
        assertThat(jdbc.queryForObject("SELECT otp_hash FROM otp_verifications", String.class)).doesNotContain(otp);
        verify(otp).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT mobile_verified FROM users", Boolean.class)).isTrue();
        assertThat(jdbc.queryForList("SELECT name FROM categories WHERE type = 'EXPENSE'", String.class))
            .containsExactlyInAnyOrder("Food", "Grocery", "Transportation", "Shopping", "Rent", "Medical",
                "Education", "Bills", "Entertainment", "Other");
        assertThat(jdbc.queryForList("SELECT name FROM categories WHERE type = 'INCOME'", String.class))
            .containsExactlyInAnyOrder("Salary", "Business", "Interest", "Other");
        verify(otp).andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("OTP_INVALID"));
    }

    @Test
    void duplicateRegistrationAndInvalidNumbersAreRejected() throws Exception {
        register();
        sendRegistration().andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("MOBILE_ALREADY_REGISTERED"));
        jsonPost("/register/send-otp", Map.of("mobileNumber", "123", "password", PASSWORD, "confirmPassword", PASSWORD))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("MOBILE_NUMBER_INVALID"));
    }

    @Test
    void otpAttemptsArePersistedAndLimited() throws Exception {
        sendRegistration();
        String otp = sms.codes.get(MOBILE);
        String wrong = otp.equals("000000") ? "000001" : "000000";
        for (int attempt = 0; attempt < 4; attempt++) {
            verify(wrong).andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("OTP_INVALID"));
        }
        verify(wrong).andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("OTP_MAX_ATTEMPTS_EXCEEDED"));
        verify(otp).andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("OTP_MAX_ATTEMPTS_EXCEEDED"));
        assertThat(jdbc.queryForObject("SELECT attempts FROM otp_verifications", Integer.class)).isEqualTo(5);
    }

    @Test
    void expiredOtpAndExpiredPendingRegistrationAreRejected() throws Exception {
        sendRegistration();
        String otp = sms.codes.get(MOBILE);
        jdbc.update("UPDATE otp_verifications SET expires_at = ?", Timestamp.from(Instant.now().minusSeconds(1)));
        verify(otp).andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("OTP_EXPIRED"));
        jdbc.update("UPDATE pending_registrations SET expires_at = ?", Timestamp.from(Instant.now().minusSeconds(1)));
        jsonPost("/register/resend-otp", Map.of("mobileNumber", MOBILE))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("OTP_EXPIRED"));
    }

    @Test
    void otpRequestsAreRateLimitedAndSupersedeOldCodes() throws Exception {
        sendRegistration();
        String oldCode = sms.codes.get(MOBILE);
        jsonPost("/register/resend-otp", Map.of("mobileNumber", MOBILE)).andExpect(status().isOk());
        String currentCode = sms.codes.get(MOBILE);
        assertThat(currentCode).isNotEqualTo(oldCode);
        verify(oldCode).andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("OTP_INVALID"));
        jsonPost("/register/resend-otp", Map.of("mobileNumber", MOBILE)).andExpect(status().isOk());
        jsonPost("/register/resend-otp", Map.of("mobileNumber", MOBILE))
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.errorCode").value("OTP_RESEND_LIMIT_EXCEEDED"));
        assertThat(currentCode).hasSize(6);
    }

        @Test
        void cooldownAndPurposeAreEnforced() throws Exception {
        sendRegistration();
        String registrationCode = sms.codes.get(MOBILE);
        jsonPost("/forgot-password/reset", Map.of("mobileNumber", MOBILE, "otp", registrationCode,
                "newPassword", NEW_PASSWORD, "confirmPassword", NEW_PASSWORD))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("PASSWORD_RESET_FAILED"));
        jdbc.update("UPDATE otp_verifications SET last_sent_at = ?", Timestamp.from(Instant.now().plusSeconds(60)));
        jsonPost("/register/resend-otp", Map.of("mobileNumber", MOBILE))
            .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.errorCode").value("OTP_RESEND_LIMIT_EXCEEDED"));
        }

        @Test
        void passwordPolicyAndConfirmationAreChecked() throws Exception {
        jsonPost("/register/send-otp", Map.of("mobileNumber", MOBILE, "password", "weak", "confirmPassword", "weak"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("PASSWORD_WEAK"));
        jsonPost("/register/send-otp", Map.of("mobileNumber", MOBILE, "password", PASSWORD, "confirmPassword", NEW_PASSWORD))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("PASSWORD_MISMATCH"));
        jsonPost("/register/send-otp", Map.of("mobileNumber", MOBILE, "password", "abcde", "confirmPassword", "abcde"))
            .andExpect(status().isOk());
        verify(sms.codes.get(MOBILE)).andExpect(status().isOk());
        login("abcde", csrf()).andExpect(status().isOk());
        }

    @Test
    void loginIssuesSecureCookieAndRejectsBadCredentialsOrAccountState() throws Exception {
        register();
        Csrf csrf = csrf();
        MvcResult login = login(PASSWORD, csrf).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.data.expiresIn").value(2220))
                .andExpect(jsonPath("$.data.user.mobileNumber").value(MOBILE))
                .andReturn();
        String setCookie = login.getResponse().getHeader("Set-Cookie");
        assertThat(setCookie).isNotNull();
        assertThat(setCookie.startsWith("__Host-refresh=")).isTrue();
        assertThat(Arrays.stream(setCookie.split(";")).skip(1).map(String::trim).toList())
                .contains("Secure", "HttpOnly", "SameSite=None", "Path=/", "Max-Age=777600");
        String rawRefresh = refreshCookie(login).getValue();
        assertThat(jdbc.queryForObject("SELECT token_hash FROM refresh_tokens", String.class)).isNotEqualTo(rawRefresh);
        String access = json(login).path("data").path("accessToken").asText();
        mvc.perform(get("/api/v1/private").header("Authorization", "Bearer " + access)).andExpect(status().isNotFound());
        login("WrongPassword123", csrf).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("INVALID_CREDENTIALS"));
        jdbc.update("UPDATE users SET mobile_verified = false");
        login(PASSWORD, csrf).andExpect(status().isForbidden()).andExpect(jsonPath("$.errorCode").value("MOBILE_NOT_VERIFIED"));
        jdbc.update("UPDATE users SET mobile_verified = true, status = 'INACTIVE'");
        login(PASSWORD, csrf).andExpect(status().isForbidden()).andExpect(jsonPath("$.errorCode").value("USER_ACCOUNT_INACTIVE"));
    }

    @Test
    void expiredAccessTokenIsRejected() throws Exception {
        register();
        Long id = jdbc.queryForObject("SELECT id FROM users", Long.class);
        String expired = Jwts.builder().subject(id.toString()).issuedAt(Date.from(Instant.now().minusSeconds(120)))
                .expiration(Date.from(Instant.now().minusSeconds(60)))
                .signWith(Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8))).compact();
        mvc.perform(get("/api/v1/private").header("Authorization", "Bearer " + expired))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.errorCode").value("INVALID_ACCESS_TOKEN"));
        String noExpiry = Jwts.builder().subject(id.toString())
            .signWith(Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8))).compact();
        mvc.perform(get("/api/v1/private").header("Authorization", "Bearer " + noExpiry))
            .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.errorCode").value("INVALID_ACCESS_TOKEN"));
    }

    @Test
    void legacyAndMalformedVersionClaimsAreRejected() throws Exception {
        register();
        Long id = jdbc.queryForObject("SELECT id FROM users", Long.class);
        var key = Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8));
        Date expiry = Date.from(Instant.now().plusSeconds(120));
        String legacy = Jwts.builder().subject(id.toString()).expiration(expiry).signWith(key).compact();
        assertAccess(legacy, false);
        for (Object version : java.util.List.of("0", -1, 0.5)) {
            String malformed = Jwts.builder().subject(id.toString()).claim("authVersion", version)
                    .expiration(expiry).signWith(key).compact();
            assertAccess(malformed, false);
        }
        Csrf csrf = csrf();
        MvcResult oldSession = login(PASSWORD, csrf).andReturn();
        MvcResult refreshed = cookiePost("/refresh", csrf, refreshCookie(oldSession)).andExpect(status().isOk()).andReturn();
        assertAccess(access(refreshed), true);
    }

    @Test
    void sameSecondRevocationUsesVersionRatherThanTimestamp() throws Exception {
        register();
        Csrf csrf = csrf();
        MvcResult login = login(PASSWORD, csrf).andExpect(status().isOk()).andReturn();
        Long id = jdbc.queryForObject("SELECT id FROM users", Long.class);
        var key = Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8));
        Date issued = Date.from(Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
        Date expiry = Date.from(issued.toInstant().plusSeconds(120));
        String old = Jwts.builder().subject(id.toString()).issuedAt(issued).expiration(expiry)
                .claim("authVersion", 0).signWith(key).compact();
        assertAccess(old, true);
        mvc.perform(post(BASE + "/logout-all").header("Authorization", "Bearer " + access(login))
                .header("X-CSRF-TOKEN", csrf.token()).cookie(csrf.cookie()))
                .andExpect(status().isOk());
        String fresh = Jwts.builder().subject(id.toString()).issuedAt(issued).expiration(expiry)
                .claim("authVersion", 1).signWith(key).compact();
        assertAccess(old, false);
        assertAccess(fresh, true);
        assertAccess(access(login(PASSWORD, csrf).andExpect(status().isOk()).andReturn()), true);
    }

    @Test
    void refreshRotatesAndReplayRevokesRemainingSessions() throws Exception {
        register();
        Csrf csrf = csrf();
        Cookie first = refreshCookie(login(PASSWORD, csrf).andExpect(status().isOk()).andReturn());
        Cookie second = refreshCookie(cookiePost("/refresh", csrf, first).andExpect(status().isOk()).andReturn());
        assertThat(second.getValue()).isNotEqualTo(first.getValue());
        cookiePost("/refresh", csrf, first).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("REFRESH_TOKEN_REVOKED"));
        cookiePost("/refresh", csrf, second).andExpect(status().isUnauthorized());
    }

    @Test
    void simultaneousRefreshCannotCreateTwoLiveSessions() throws Exception {
        register();
        Csrf csrf = csrf();
        Cookie token = refreshCookie(login(PASSWORD, csrf).andExpect(status().isOk()).andReturn());
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Integer> first = executor.submit(() -> {
                start.await();
                return cookiePost("/refresh", csrf, token).andReturn().getResponse().getStatus();
            });
            Future<Integer> second = executor.submit(() -> {
                start.await();
                return cookiePost("/refresh", csrf, token).andReturn().getResponse().getStatus();
            });
            start.countDown();
            assertThat(java.util.List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 401);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM refresh_tokens WHERE revoked = false", Integer.class)).isZero();
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void expiredRefreshTokenIsRejected() throws Exception {
        register();
        Csrf csrf = csrf();
        Cookie token = refreshCookie(login(PASSWORD, csrf).andExpect(status().isOk()).andReturn());
        jdbc.update("UPDATE refresh_tokens SET expires_at = ?", Timestamp.from(Instant.now().minusSeconds(1)));
        cookiePost("/refresh", csrf, token).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("REFRESH_TOKEN_EXPIRED"));
    }

    @Test
    void logoutAndLogoutAllRevokeSessions() throws Exception {
        register();
        Csrf csrf = csrf();
        MvcResult firstLogin = login(PASSWORD, csrf).andExpect(status().isOk()).andReturn();
        Cookie first = refreshCookie(firstLogin);
        MvcResult secondLogin = login(PASSWORD, csrf).andExpect(status().isOk()).andReturn();
        Cookie second = refreshCookie(secondLogin);
        MvcResult other = otherUserLogin(csrf);
        cookiePost("/logout", csrf, first).andExpect(status().isOk());
        assertAccess(access(firstLogin), true);
        String access = json(firstLogin).path("data").path("accessToken").asText();
        mvc.perform(post(BASE + "/logout-all").header("Authorization", "Bearer " + access)
                        .header("X-CSRF-TOKEN", csrf.token()).cookie(csrf.cookie(), second))
                .andExpect(status().isOk());
        assertAccess(access(firstLogin), false);
        assertAccess(access(secondLogin), false);
        assertAccess(access(other), true);
        cookiePost("/refresh", csrf, second).andExpect(status().isUnauthorized());
        cookiePost("/refresh", csrf, refreshCookie(other)).andExpect(status().isOk());
        assertAccess(access(login(PASSWORD, csrf).andExpect(status().isOk()).andReturn()), true);
    }

    @Test
    void authenticatedRequestsDoNotClearCsrfCookieBeforeLogout() throws Exception {
        register();
        Csrf csrf = csrf();
        MvcResult login = login(PASSWORD, csrf).andExpect(status().isOk()).andReturn();
        Cookie refresh = refreshCookie(login);
        String access = json(login).path("data").path("accessToken").asText();

        MvcResult profile = mvc.perform(get("/api/v1/users/me")
                        .header("Authorization", "Bearer " + access).cookie(csrf.cookie(), refresh))
                .andExpect(status().isOk()).andReturn();
        assertThat(profile.getResponse().getHeaders("Set-Cookie"))
                .noneMatch(header -> header.startsWith("__Host-XSRF-TOKEN="));
        mvc.perform(post(BASE + "/logout").cookie(refresh)).andExpect(status().isForbidden());
        mvc.perform(post(BASE + "/logout-all").header("Authorization", "Bearer " + access).cookie(refresh))
                .andExpect(status().isForbidden());
        cookiePost("/logout", csrf, refresh).andExpect(status().isOk());
        cookiePost("/refresh", csrf, refresh).andExpect(status().isUnauthorized());
    }

    @Test
    void passwordResetRevokesSessionsAndDoesNotRevealUnknownAccounts() throws Exception {
        register();
        Csrf csrf = csrf();
        MvcResult first = login(PASSWORD, csrf).andExpect(status().isOk()).andReturn();
        MvcResult second = login(PASSWORD, csrf).andExpect(status().isOk()).andReturn();
        MvcResult other = otherUserLogin(csrf);
        jsonPost("/forgot-password/send-otp", Map.of("mobileNumber", MOBILE)).andExpect(status().isOk());
        String otp = sms.codes.get(MOBILE);
        jsonPost("/forgot-password/reset", Map.of("mobileNumber", MOBILE, "otp", otp,
                        "newPassword", NEW_PASSWORD, "confirmPassword", NEW_PASSWORD)).andExpect(status().isOk());
        assertAccess(access(first), false);
        assertAccess(access(second), false);
        assertAccess(access(other), true);
        cookiePost("/refresh", csrf, refreshCookie(first)).andExpect(status().isUnauthorized());
        cookiePost("/refresh", csrf, refreshCookie(second)).andExpect(status().isUnauthorized());
        cookiePost("/refresh", csrf, refreshCookie(other)).andExpect(status().isOk());
        login(PASSWORD, csrf).andExpect(status().isUnauthorized());
        assertAccess(access(login(NEW_PASSWORD, csrf).andExpect(status().isOk()).andReturn()), true);
        jsonPost("/forgot-password/reset", Map.of("mobileNumber", MOBILE, "otp", otp,
                        "newPassword", NEW_PASSWORD, "confirmPassword", NEW_PASSWORD))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("PASSWORD_RESET_FAILED"));
        jsonPost("/forgot-password/send-otp", Map.of("mobileNumber", "+919876543211")).andExpect(status().isOk());
        jsonPost("/forgot-password/reset", Map.of("mobileNumber", "+919876543211", "otp", "000000",
                        "newPassword", NEW_PASSWORD, "confirmPassword", NEW_PASSWORD))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("PASSWORD_RESET_FAILED"));
    }

    @Test
    void resetRequestDoesNotRevealSmsDeliveryFailure() throws Exception {
        register();
        sms.fail = true;
        jsonPost("/forgot-password/send-otp", Map.of("mobileNumber", MOBILE)).andExpect(status().isOk());
        jsonPost("/forgot-password/send-otp", Map.of("mobileNumber", "+919876543211")).andExpect(status().isOk());
    }

    @Test
    void passwordChangeRequiresAuthenticationAndRevokesSessions() throws Exception {
        register();
        Csrf csrf = csrf();
        MvcResult login = login(PASSWORD, csrf).andExpect(status().isOk()).andReturn();
        MvcResult second = login(PASSWORD, csrf).andExpect(status().isOk()).andReturn();
        MvcResult other = otherUserLogin(csrf);
        Cookie token = refreshCookie(login);
        String access = json(login).path("data").path("accessToken").asText();
        Map<String, String> body = Map.of("currentPassword", PASSWORD, "newPassword", NEW_PASSWORD, "confirmPassword", NEW_PASSWORD);
        jsonPost("/change-password", body).andExpect(status().isUnauthorized());
        Map<String, String> wrong = Map.of("currentPassword", "WrongPassword123", "newPassword", NEW_PASSWORD,
                "confirmPassword", NEW_PASSWORD);
        mvc.perform(post(BASE + "/change-password").contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + access).content(mapper.writeValueAsString(wrong)))
                .andExpect(status().isUnauthorized());
        assertAccess(access, true);
        mvc.perform(post(BASE + "/change-password").contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + access).content(mapper.writeValueAsString(body)))
                .andExpect(status().isOk());
        cookiePost("/refresh", csrf, token).andExpect(status().isUnauthorized());
        cookiePost("/refresh", csrf, refreshCookie(second)).andExpect(status().isUnauthorized());
        cookiePost("/refresh", csrf, refreshCookie(other)).andExpect(status().isOk());
        assertAccess(access, false);
        assertAccess(access(second), false);
        assertAccess(access(other), true);
        assertAccess(access(login(NEW_PASSWORD, csrf).andExpect(status().isOk()).andReturn()), true);
    }

    @Test
    void refreshAndEachRevocationSerializeInEitherLockOrder() throws Exception {
        register();
        Csrf csrf = csrf();
        for (String scenario : java.util.List.of("logout-all:refresh", "logout-all:revoke",
                "change-password:refresh", "change-password:revoke", "reset-password:refresh", "reset-password:revoke")) {
            String action = scenario.substring(0, scenario.indexOf(':'));
            boolean refreshFirst = scenario.endsWith(":refresh");
            jdbc.update("UPDATE users SET password_hash = ? WHERE mobile_number = ?", passwords.encode(PASSWORD), MOBILE);
            MvcResult login = login(PASSWORD, csrf).andExpect(status().isOk()).andReturn();
            Cookie refresh = refreshCookie(login);
            Long id = jdbc.queryForObject("SELECT id FROM users WHERE mobile_number = ?", Long.class, MOBILE);
            if (action.equals("reset-password")) {
                jsonPost("/forgot-password/send-otp", Map.of("mobileNumber", MOBILE)).andExpect(status().isOk());
            }
            String otp = sms.codes.get(MOBILE);
            ExecutorService executor = Executors.newFixedThreadPool(2);
            CountDownLatch locked = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch competitorStarted = new CountDownLatch(1);
            try {
                Future<TokenService.IssuedTokens> first = executor.submit(() -> transactions.execute(status -> {
                    users.findByIdForUpdate(id).orElseThrow();
                    TokenService.IssuedTokens rotated = null;
                    if (refreshFirst) rotated = tokens.rotate(refresh.getValue());
                    else revokeSessions(action, id, otp);
                    locked.countDown();
                    try {
                        if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Timed out waiting for release");
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(exception);
                    }
                    return rotated;
                }));
                assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
                Future<?> competitor = executor.submit(() -> {
                    competitorStarted.countDown();
                    if (refreshFirst) revokeSessions(action, id, otp);
                    else tokens.rotate(refresh.getValue());
                });
                assertThat(competitorStarted.await(10, TimeUnit.SECONDS)).isTrue();
                org.assertj.core.api.Assertions.assertThatThrownBy(() -> competitor.get(300, TimeUnit.MILLISECONDS))
                        .isInstanceOf(TimeoutException.class);
                release.countDown();
                TokenService.IssuedTokens rotated = first.get(10, TimeUnit.SECONDS);
                if (refreshFirst) {
                    competitor.get(10, TimeUnit.SECONDS);
                    assertAccess(rotated.response().accessToken(), false);
                    cookiePost("/refresh", csrf, new Cookie("__Host-refresh", rotated.refreshToken()))
                            .andExpect(status().isUnauthorized());
                } else {
                    org.assertj.core.api.Assertions.assertThatThrownBy(() -> competitor.get(10, TimeUnit.SECONDS))
                            .hasCauseInstanceOf(com.moneymanager.common.exception.ApiException.class);
                }
                assertAccess(access(login), false);
                cookiePost("/refresh", csrf, refresh).andExpect(status().isUnauthorized());
            } finally {
                release.countDown();
                executor.shutdownNow();
                executor.awaitTermination(10, TimeUnit.SECONDS);
            }
        }

    }

    @Test
    void rolledBackRevocationPreservesAccessAndRefresh() throws Exception {
        register();
        Csrf csrf = csrf();
        MvcResult login = login(PASSWORD, csrf).andExpect(status().isOk()).andReturn();
        Long id = jdbc.queryForObject("SELECT id FROM users WHERE mobile_number = ?", Long.class, MOBILE);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
            auth.logoutAll(id);
            throw new IllegalStateException("rollback");
        })).isInstanceOf(IllegalStateException.class);
        assertAccess(access(login), true);
        cookiePost("/refresh", csrf, refreshCookie(login)).andExpect(status().isOk());
    }

    @Test
    void loginWaitingForPasswordChangeCannotIssueSessionUsingOldPassword() throws Exception {
        register();
        Csrf csrf = csrf();
        Long id = jdbc.queryForObject("SELECT id FROM users WHERE mobile_number = ?", Long.class, MOBILE);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch changed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch loginStarted = new CountDownLatch(1);
        try {
            Future<?> change = executor.submit(() -> transactions.executeWithoutResult(status -> {
                auth.changePassword(id, new ChangePasswordRequest(PASSWORD, NEW_PASSWORD, NEW_PASSWORD));
                changed.countDown();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Timed out waiting for release");
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(exception);
                }
            }));
            assertThat(changed.await(10, TimeUnit.SECONDS)).isTrue();
            Future<?> oldLogin = executor.submit(() -> {
                loginStarted.countDown();
                auth.login(new LoginRequest(MOBILE, PASSWORD));
            });
            assertThat(loginStarted.await(10, TimeUnit.SECONDS)).isTrue();
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> oldLogin.get(300, TimeUnit.MILLISECONDS))
                    .isInstanceOf(TimeoutException.class);
            release.countDown();
            change.get(10, TimeUnit.SECONDS);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> oldLogin.get(10, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(com.moneymanager.common.exception.ApiException.class);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM refresh_tokens WHERE revoked = false", Integer.class))
                    .isZero();
            assertAccess(access(login(NEW_PASSWORD, csrf).andExpect(status().isOk()).andReturn()), true);
        } finally {
            release.countDown();
            executor.shutdownNow();
            executor.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void cookieOperationsRequireCsrf() throws Exception {
        mvc.perform(post(BASE + "/login").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("mobileNumber", MOBILE, "password", PASSWORD))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.errorCode").value("FORBIDDEN"));
        mvc.perform(post(BASE + "/refresh")).andExpect(status().isForbidden());
    }

    @Test
    void csrfCookieRemainsSecureAndHttpOnly() throws Exception {
        MvcResult result = mvc.perform(get(BASE + "/csrf")).andExpect(status().isOk()).andReturn();
        String setCookie = result.getResponse().getHeader("Set-Cookie");
        assertThat(setCookie).isNotNull();
        assertThat(setCookie.startsWith("__Host-XSRF-TOKEN=")).isTrue();
        assertThat(Arrays.stream(setCookie.split(";")).skip(1).map(String::trim).toList())
                .contains("Secure", "HttpOnly", "Path=/");
        assertThat(result.getResponse().getCookie("__Host-XSRF-TOKEN").getAttribute("SameSite"))
                .isEqualTo("None");
    }

    private void register() throws Exception {
        sendRegistration().andExpect(status().isOk());
        verify(sms.codes.get(MOBILE)).andExpect(status().isOk());
    }

    private org.springframework.test.web.servlet.ResultActions sendRegistration() throws Exception {
        return jsonPost("/register/send-otp", Map.of("mobileNumber", MOBILE, "password", PASSWORD, "confirmPassword", PASSWORD));
    }

    private org.springframework.test.web.servlet.ResultActions verify(String otp) throws Exception {
        return jsonPost("/register/verify-otp", Map.of("mobileNumber", MOBILE, "otp", otp));
    }

    private org.springframework.test.web.servlet.ResultActions jsonPost(String path, Object body) throws Exception {
        return mvc.perform(post(BASE + path).contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)));
    }

    private Csrf csrf() throws Exception {
        MvcResult result = mvc.perform(get(BASE + "/csrf")).andExpect(status().isOk()).andReturn();
        String token = json(result).path("data").path("token").asText();
        Cookie cookie = result.getResponse().getCookie("__Host-XSRF-TOKEN");
        assertThat(cookie).isNotNull();
        return new Csrf(token, cookie);
    }

    private org.springframework.test.web.servlet.ResultActions login(String password, Csrf csrf) throws Exception {
        return login(MOBILE, password, csrf);
    }

    private org.springframework.test.web.servlet.ResultActions login(String mobile, String password, Csrf csrf) throws Exception {
        return mvc.perform(post(BASE + "/login").contentType(MediaType.APPLICATION_JSON)
                .cookie(csrf.cookie()).header("X-CSRF-TOKEN", csrf.token())
                .content(mapper.writeValueAsString(Map.of("mobileNumber", mobile, "password", password))));
    }

    private MvcResult otherUserLogin(Csrf csrf) throws Exception {
        jdbc.update("INSERT INTO users (mobile_number, password_hash, mobile_verified, status, created_at, updated_at) "
                        + "VALUES (?, ?, true, 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                "+919876543212", passwords.encode(PASSWORD));
        return login("+919876543212", PASSWORD, csrf).andExpect(status().isOk()).andReturn();
    }

    private void revokeSessions(String action, Long id, String otp) {
        switch (action) {
            case "logout-all" -> auth.logoutAll(id);
            case "change-password" -> auth.changePassword(id, new ChangePasswordRequest(PASSWORD, NEW_PASSWORD, NEW_PASSWORD));
            case "reset-password" -> auth.resetPassword(new ResetPasswordRequest(MOBILE, otp, NEW_PASSWORD, NEW_PASSWORD));
            default -> throw new IllegalArgumentException("Unexpected revocation action");
        }
    }

    private String access(MvcResult result) throws Exception {
        return json(result).path("data").path("accessToken").asText();
    }

    private void assertAccess(String access, boolean valid) throws Exception {
        var result = mvc.perform(get("/api/v1/users/me").header("Authorization", "Bearer " + access));
        if (valid) result.andExpect(status().isOk());
        else result.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.errorCode").value("INVALID_ACCESS_TOKEN"));
    }

    private org.springframework.test.web.servlet.ResultActions cookiePost(String path, Csrf csrf, Cookie refresh) throws Exception {
        MockHttpServletRequestBuilder request = post(BASE + path).cookie(csrf.cookie(), refresh)
                .header("X-CSRF-TOKEN", csrf.token());
        return mvc.perform(request);
    }

    private Cookie refreshCookie(MvcResult result) {
        Cookie cookie = result.getResponse().getCookie("__Host-refresh");
        assertThat(cookie).isNotNull();
        return cookie;
    }

    private JsonNode json(MvcResult result) throws Exception {
        return mapper.readTree(result.getResponse().getContentAsString());
    }

    record Csrf(String token, Cookie cookie) {}

    @TestConfiguration
    static class SmsTestConfig {
        @Bean @Primary
        TestSmsService testSmsService() {
            return new TestSmsService();
        }
    }

    static class TestSmsService implements SmsService {
        final Map<String, String> codes = new ConcurrentHashMap<>();
        boolean fail;

        @Override
        public void sendOtp(String mobileNumber, String otp) {
            if (fail) {
                throw new SmsDeliveryException();
            }
            codes.put(mobileNumber, otp);
        }
    }
}