package com.moneymanager.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moneymanager.common.exception.ApiException;
import com.moneymanager.security.JwtService;
import com.moneymanager.transaction.service.FinancialIdempotencyStore.StoredResponse;
import com.moneymanager.user.dto.GroupIdentityDtos.ActivateRequest;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import com.moneymanager.user.service.GroupIdentityService;
import com.moneymanager.user.service.UserCodeGenerator;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {"app.groups.lookup-max-requests=6", "app.groups.activation-max-attempts=4"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GroupIdentityTests {
    static final String IDENTITY = "/api/v1/users/me/group-identity";
    static final String LOOKUP = "/api/v1/group-users/lookup";
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwords;
    @Autowired private JwtService jwt;
    @Autowired private GroupIdentityService service;
    @MockitoSpyBean private UserCodeGenerator codes;
    private User alice;
    private String aliceBearer;
    private String bobBearer;

    @BeforeEach
    void setUp() {
        clean(jdbc);
        alice = createUser(users, passwords, "+919876543220");
        alice.setDisplayName("Alice Sharma");
        users.saveAndFlush(alice);
        aliceBearer = bearer(alice);
        bobBearer = bearer(createUser(users, passwords, "+919876543221"));
    }

    @AfterEach
    void cleanUp() {
        clean(jdbc);
    }

    /** Identity rows reference users, so they must not outlive this class. */
    static void clean(JdbcTemplate jdbc) {
        for (String table : List.of("group_settlement_receipt_allocations", "group_settlement_transitions",
                "personal_group_projection_expenses", "personal_group_projection_snapshots",
                "personal_group_projection_postings", "personal_group_reconciliation_items",
                "personal_group_projection_heads", "personal_group_party_mappings",
                "group_financial_events", "group_receipt_compensation_heads", "group_settlement_compensations",
                "group_settlement_receipts", "group_settlements", "group_positions", "group_expense_allocations",
                "group_expense_revisions", "group_expenses", "group_business_entities", "group_audit_events",
                "group_invite_links", "group_invitations",
                "group_categories", "group_memberships", "expense_groups", "group_identity_rate_limits", "group_identities", "personal_debt_payments",
                "personal_debt_events", "personal_debt_origins", "personal_reporting_components",
                "personal_operation_revisions", "personal_operations", "repayments", "transaction_dependencies",
                "financial_transaction_categories", "transaction_revisions", "account_entries", "financial_write_requests",
                "financial_transactions", "accounts", "categories", "refresh_tokens", "pending_registrations",
                "otp_verifications", "users")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    @Test
    void inactiveUsersKeepExistingBehaviourAndSeeEmptyIdentity() throws Exception {
        mvc.perform(get(IDENTITY).header("Authorization", aliceBearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.activated").value(false))
                .andExpect(jsonPath("$.data.username").doesNotExist())
                .andExpect(jsonPath("$.data.userCode").doesNotExist())
                .andExpect(jsonPath("$.data.groupUserRef").doesNotExist());
        mvc.perform(get("/api/v1/users/me").header("Authorization", aliceBearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mobileNumber").value("+919876543220"))
                .andExpect(jsonPath("$.data.displayName").value("Alice Sharma"));
        mvc.perform(get("/api/v1/capabilities").header("Authorization", aliceBearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.groupIdentity").value(true))
                .andExpect(jsonPath("$.data.groupFinancials").value(true))
                .andExpect(jsonPath("$.data.groupSettlements").value(true))
                .andExpect(jsonPath("$.data.groupMembership").value(true))
                .andExpect(jsonPath("$.data.groupSharedExpenses").value(true))
                .andExpect(jsonPath("$.data.personalExpenseOperations").value(true));
        assertThat(count("group_identities")).isZero();
        mvc.perform(get(IDENTITY)).andExpect(status().isUnauthorized());
    }

    @Test
    void activatesOnceAndRepeatsAreIdempotentButImmutable() throws Exception {
        JsonNode created = body(activate(aliceBearer, null, Map.of("username", "Alice_01")).andExpect(status().isCreated()));
        String code = created.path("data").path("userCode").stringValue();
        String ref = created.path("data").path("groupUserRef").stringValue();
        assertThat(code).matches("U[0-9A-HJKMNP-TV-Z]{26}");
        assertThat(ref).matches("gu_[0-9A-HJKMNP-TV-Z]{26}").doesNotContain(code.substring(1));
        assertThat(created.path("data").path("username").stringValue()).isEqualTo("alice_01");
        assertThat(created.path("data").path("activated").booleanValue()).isTrue();
        assertThat(created.path("data").path("displayName").stringValue()).isEqualTo("Alice Sharma");

        activate(aliceBearer, null, Map.of("username", "ALICE_01")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userCode").value(code)).andExpect(jsonPath("$.data.username").value("alice_01"))
                .andExpect(jsonPath("$.data.groupUserRef").value(ref));
        activate(aliceBearer, null, Map.of("username", "alice_02")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("GROUP_IDENTITY_IMMUTABLE"));
        mvc.perform(get(IDENTITY).header("Authorization", aliceBearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userCode").value(code)).andExpect(jsonPath("$.data.groupUserRef").value(ref));
        assertThat(count("group_identities")).isEqualTo(1);
        // Neither public identifier is tied to the phone number or numeric user ID.
        assertThat(code).doesNotContain("9876543220").doesNotContain(String.valueOf(alice.getId()));
        assertThat(ref).doesNotContain("9876543220").doesNotContain(String.valueOf(alice.getId()));
    }

    @Test
    void rejectsInvalidReservedAndTakenUsernamesWithoutWriting() throws Exception {
        for (String invalid : List.of("ab", "1abc", "_abc", "a b", " alice", "alice ", "al-ice", "al.ice", "álice",
                "alice\u0130", "a".repeat(31), "", "Admin", "ROOT", "money_manager")) {
            activate(aliceBearer, null, Map.of("username", invalid)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("USERNAME_INVALID"))
                    .andExpect(jsonPath("$.errors.username").exists());
        }
        activate(aliceBearer, null, Map.of("username", 12345)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("USERNAME_INVALID"));
        activate(aliceBearer, null, Map.of()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("USERNAME_INVALID"));
        activate(aliceBearer, null, Map.of("username", "alice", "userCode", "U00000000000000000000000000"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors.userCode").exists());
        assertThat(count("group_identities")).isZero();
        activate(aliceBearer, null, Map.of("username", "a" + "b".repeat(29))).andExpect(status().isCreated());

        activate(bobBearer, null, Map.of("username", "A" + "B".repeat(29))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("USERNAME_TAKEN"));
        activate(bobBearer, null, Map.of("username", "bob")).andExpect(status().isCreated());
        assertThat(count("group_identities")).isEqualTo(2);
    }

    @Test
    void keyedActivationReplaysTheOriginalResponseAndRejectsChangedPayload() throws Exception {
        String first = activate(aliceBearer, "activate-1", Map.of("username", "alice")).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String replay = activate(aliceBearer, "activate-1", Map.of("username", "ALICE")).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        assertThat(replay).isEqualTo(first);
        activate(aliceBearer, "activate-1", Map.of("username", "alice2")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_PAYLOAD_MISMATCH"));
        activate(aliceBearer, "bad key!", Map.of("username", "alice")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("BAD_REQUEST"));
        assertThat(count("group_identities")).isEqualTo(1);
    }

    @Test
    void retriesAForcedUserCodeCollisionInAFreshTransaction() throws Exception {
        String taken = body(activate(bobBearer, null, Map.of("username", "bob")).andExpect(status().isCreated()))
                .path("data").path("userCode").stringValue();
        doReturn(taken).doCallRealMethod().when(codes).next();
        String code = body(activate(aliceBearer, "collide", Map.of("username", "alice")).andExpect(status().isCreated()))
                .path("data").path("userCode").stringValue();
        assertThat(code).isNotEqualTo(taken).matches("U[0-9A-HJKMNP-TV-Z]{26}");
        assertThat(count("group_identities")).isEqualTo(2);
        assertThat(count("financial_write_requests")).isEqualTo(1);
    }

    @Test
    void retriesAForcedGroupUserRefCollisionInAFreshTransaction() throws Exception {
        String taken = body(activate(bobBearer, null, Map.of("username", "bob")).andExpect(status().isCreated()))
                .path("data").path("groupUserRef").stringValue();
        doReturn(taken).doCallRealMethod().when(codes).nextGroupUserRef();
        String ref = body(activate(aliceBearer, null, Map.of("username", "alice")).andExpect(status().isCreated()))
                .path("data").path("groupUserRef").stringValue();
        assertThat(ref).isNotEqualTo(taken).matches("gu_[0-9A-HJKMNP-TV-Z]{26}");
        assertThat(count("group_identities")).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(DISTINCT group_user_ref) FROM group_identities", Integer.class))
                .isEqualTo(2);
    }

    @Test
    void exhaustedCodeRetriesFailExplicitlyWithoutPartialActivation() throws Exception {
        String taken = body(activate(bobBearer, null, Map.of("username", "bob")).andExpect(status().isCreated()))
                .path("data").path("userCode").stringValue();
        doReturn(taken).when(codes).next();
        activate(aliceBearer, "exhaust", Map.of("username", "alice")).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.errorCode").value("GROUP_IDENTITY_UNAVAILABLE"));
        assertThat(count("group_identities")).isEqualTo(1);
        assertThat(count("financial_write_requests")).isZero();
        doCallRealMethod().when(codes).next();
        activate(aliceBearer, "exhaust", Map.of("username", "alice")).andExpect(status().isCreated());
    }

    @Test
    void lookupIsExactMinimalAndRequiresActivation() throws Exception {
        mvc.perform(post(LOOKUP).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("kind", "USERNAME", "value", "alice"))))
                .andExpect(status().isUnauthorized());
        lookup(bobBearer, "USERNAME", "alice").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("GROUP_IDENTITY_REQUIRED"));

        JsonNode aliceIdentity = body(activate(aliceBearer, null, Map.of("username", "alice")).andExpect(status().isCreated()))
                .path("data");
        String code = aliceIdentity.path("userCode").stringValue();
        String ref = aliceIdentity.path("groupUserRef").stringValue();
        activate(bobBearer, null, Map.of("username", "bob")).andExpect(status().isCreated());

        for (String[] query : List.of(new String[] {"USERNAME", "alice"}, new String[] {"USERNAME", "ALICE"},
                new String[] {"USER_CODE", code})) {
            String raw = lookup(bobBearer, query[0], query[1]).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            JsonNode data = mapper.readTree(raw).path("data");
            Set<String> fields = new HashSet<>(data.propertyNames());
            assertThat(fields).containsExactlyInAnyOrder("username", "userCode", "groupUserRef", "displayName");
            assertThat(data.path("username").stringValue()).isEqualTo("alice");
            assertThat(data.path("userCode").stringValue()).isEqualTo(code);
            assertThat(data.path("groupUserRef").stringValue()).isEqualTo(ref);
            assertThat(data.path("displayName").stringValue()).isEqualTo("Alice Sharma");
            assertThat(raw).doesNotContain("9876543220").doesNotContain("\"id\"").doesNotContain("userId")
                    .doesNotContain("activatedAt");
        }
        clearLimits();
        Set<String> misses = new HashSet<>();
        for (String[] query : List.of(new String[] {"USERNAME", "ali"}, new String[] {"USERNAME", "nobody"},
                new String[] {"USERNAME", "admin"}, new String[] {"USER_CODE", code.toLowerCase()},
                new String[] {"USER_CODE", code.substring(0, 10)}, new String[] {"USERNAME", "+919876543220"},
                new String[] {"USER_CODE", ref}, new String[] {"USERNAME", ref})) {
            clearLimits();
            JsonNode miss = body(lookup(bobBearer, query[0], query[1]).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.errorCode").value("GROUP_USER_NOT_FOUND")));
            ((tools.jackson.databind.node.ObjectNode) miss).remove("timestamp");
            misses.add(miss.toString());
        }
        assertThat(misses).hasSize(1);

        // An existing app user who has not activated Groups is indistinguishable from an unknown user.
        User carol = createUser(users, passwords, "+919876543222");
        clearLimits();
        JsonNode inactive = body(lookup(bobBearer, "USERNAME", "carol").andExpect(status().isNotFound()));
        ((tools.jackson.databind.node.ObjectNode) inactive).remove("timestamp");
        assertThat(misses).containsExactly(inactive.toString());
        assertThat(carol.getId()).isNotNull();

        lookup(bobBearer, "EMAIL", "alice").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
        mvc.perform(post(LOOKUP).header("Authorization", bobBearer).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("kind", "USERNAME", "value", "alice", "prefix", true))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.prefix").exists());
    }

    @Test
    void lookupAndActivationAttemptsAreRateLimitedPerUser() throws Exception {
        activate(aliceBearer, null, Map.of("username", "alice")).andExpect(status().isCreated());
        activate(bobBearer, null, Map.of("username", "bob")).andExpect(status().isCreated());
        for (int index = 0; index < 6; index++) lookup(bobBearer, "USERNAME", "nobody" + index).andExpect(status().isNotFound());
        lookup(bobBearer, "USERNAME", "alice").andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.errorCode").value("GROUP_IDENTITY_RATE_LIMITED"));
        lookup(aliceBearer, "USERNAME", "bob").andExpect(status().isOk());

        String carol = bearer(createUser(users, passwords, "+919876543223"));
        for (int index = 0; index < 4; index++) {
            activate(carol, null, Map.of("username", index % 2 == 0 ? "alice" : "bob")).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.errorCode").value("USERNAME_TAKEN"));
        }
        activate(carol, null, Map.of("username", "carol")).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.errorCode").value("GROUP_IDENTITY_RATE_LIMITED"));
        assertThat(count("group_identities")).isEqualTo(2);
    }

    @Test
    void simultaneousSameUsernameActivationHasExactlyOneWinner() throws Exception {
        int contenders = 6;
        List<Long> ids = new ArrayList<>();
        for (int index = 0; index < contenders; index++) {
            ids.add(createUser(users, passwords, "+91987654330" + index).getId());
        }
        CyclicBarrier start = new CyclicBarrier(contenders);
        ExecutorService pool = Executors.newFixedThreadPool(contenders);
        try {
            List<Future<Object>> results = new ArrayList<>();
            for (Long id : ids) {
                results.add(pool.submit(() -> {
                    ActivateRequest request = new ActivateRequest();
                    request.setUsername(mapper.readTree("\"Shared_Name\""));
                    start.await(10, TimeUnit.SECONDS);
                    try {
                        return service.activate(id, null, request);
                    } catch (ApiException exception) {
                        return exception.getCode().name();
                    }
                }));
            }
            Map<String, Integer> outcomes = new LinkedHashMap<>();
            for (Future<Object> result : results) {
                Object value = result.get(60, TimeUnit.SECONDS);
                String key = value instanceof StoredResponse stored ? "STATUS_" + stored.status() : value.toString();
                outcomes.merge(key, 1, Integer::sum);
            }
            assertThat(outcomes).containsEntry("STATUS_201", 1).containsEntry("USERNAME_TAKEN", contenders - 1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM group_identities WHERE username = 'shared_name'", Integer.class))
                .isEqualTo(1);
        assertThat(count("group_identities")).isEqualTo(1);
    }

    @Test
    void simultaneousActivationsBySameUserCreateOneIdentity() throws Exception {
        int attempts = 4;
        CyclicBarrier start = new CyclicBarrier(attempts);
        ExecutorService pool = Executors.newFixedThreadPool(attempts);
        try {
            List<Future<StoredResponse>> results = new ArrayList<>();
            for (int index = 0; index < attempts; index++) {
                results.add(pool.submit(() -> {
                    ActivateRequest request = new ActivateRequest();
                    request.setUsername(mapper.readTree("\"alice\""));
                    start.await(10, TimeUnit.SECONDS);
                    return service.activate(alice.getId(), null, request);
                }));
            }
            Set<String> codesSeen = new HashSet<>();
            int created = 0;
            for (Future<StoredResponse> result : results) {
                StoredResponse stored = result.get(60, TimeUnit.SECONDS);
                if (stored.status() == 201) created++;
                codesSeen.add(mapper.readTree(stored.body()).path("data").path("userCode").stringValue());
            }
            assertThat(created).isEqualTo(1);
            assertThat(codesSeen).hasSize(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(count("group_identities")).isEqualTo(1);
    }

    private ResultActions activate(String bearer, String key, Map<String, ?> body) throws Exception {
        var request = post(IDENTITY).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(body));
        if (key != null) request.header("Idempotency-Key", key);
        return mvc.perform(request);
    }

    private ResultActions lookup(String bearer, String kind, String value) throws Exception {
        return mvc.perform(post(LOOKUP).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("kind", kind, "value", value))));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return mapper.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private void clearLimits() {
        jdbc.update("DELETE FROM group_identity_rate_limits");
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private String bearer(User user) {
        return "Bearer " + jwt.createAccessToken(user.getId());
    }

    static User createUser(UserRepository users, PasswordEncoder passwords, String mobileNumber) {
        User user = new User();
        user.setMobileNumber(mobileNumber);
        user.setPasswordHash(passwords.encode("StrongPassword123"));
        user.setMobileVerified(true);
        user.setStatus("ACTIVE");
        user.setCreatedAt(Instant.now());
        user.setUpdatedAt(Instant.now());
        return users.saveAndFlush(user);
    }
}
