package com.moneymanager.group;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moneymanager.security.JwtService;
import com.moneymanager.user.GroupIdentityTestSupport;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GroupProjectionTests {
    private static final String GROUPS = "/api/v1/groups";
    private static final String PROJECTIONS = "/api/v1/users/me/group-projections";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwords;
    @Autowired private JwtService jwt;
    private int phone;
    private Actor alice;
    private Actor bob;

    private record Actor(User user, String bearer) {}

    @BeforeEach
    void setUp() throws Exception {
        GroupIdentityTestSupport.clean(jdbc);
        phone = 0;
        alice = actor("alice");
        bob = actor("bob");
    }

    @AfterEach
    void cleanUp() {
        GroupIdentityTestSupport.clean(jdbc);
    }

    @Test
    void sharedExpenseImportsArePrivatePerMemberAndIdempotent() throws Exception {
        long groupId = createGroup(alice, "Trip", "SHARED_EXPENSES");
        long aliceMembership = myMembership(alice, groupId);
        long bobMembership = join(bob, createLink(alice, groupId));
        long aliceMoney = account(alice, "Trip money", "MONEY", "CASH", "2000.00");
        long aliceBob = account(alice, "Bob", "PERSON", null, "0.00");
        long bobMoney = account(bob, "Daily money", "MONEY", "CASH", "1000.00");
        long bobAlice = account(bob, "Alice", "PERSON", null, "0.00");
        long aliceFood = category(alice, "Trip food");
        long bobFood = category(bob, "Trip food");

        Map<String, Object> createBody = GroupExpenseTests.expense(groupRevision(groupId), "1000.00", "EXACT",
                List.of(Map.of("membershipId", aliceMembership, "amount", new BigDecimal("400.00")),
                        Map.of("membershipId", bobMembership, "amount", new BigDecimal("600.00"))));
        long expenseId = data(send(post(GROUPS + "/" + groupId + "/expenses"), alice, "shared-expense", createBody)
                .andExpect(status().isCreated())).path("resourceId").longValue();
        int groupEvents = count("group_financial_events");

        Map<String, Object> aliceRequest = projectionRequest(0, null, "PAYER_LINKED", aliceFood, aliceMoney,
                List.of(memberMapping(bobMembership, aliceBob)));
        JsonNode alicePreview = data(send(post(PROJECTIONS + "/expenses/" + expenseId + "/preview"), alice, null,
                aliceRequest).andExpect(status().isOk()));
        assertThat(alicePreview.path("expenseAmount").decimalValue()).isEqualByComparingTo("400.00");
        assertThat(alicePreview.path("moneyChange").decimalValue()).isEqualByComparingTo("-1000.00");
        assertThat(effects(alicePreview.path("privateEffects"))).containsEntry(aliceMoney, new BigDecimal("-1000.00"))
                .containsEntry(aliceBob, new BigDecimal("600.00"));
        String aliceAck = acceptExpense(alice, expenseId, "alice-projection", aliceRequest);
        assertThat(acceptExpense(alice, expenseId, "alice-projection", aliceRequest)).isEqualTo(aliceAck);

        Map<String, Object> bobRequest = projectionRequest(0, null, "PARTICIPANT_SHARE", bobFood, null,
                List.of(memberMapping(aliceMembership, bobAlice)));
        JsonNode bobPreview = data(send(post(PROJECTIONS + "/expenses/" + expenseId + "/preview"), bob, null,
                bobRequest).andExpect(status().isOk()));
        assertThat(bobPreview.path("expenseAmount").decimalValue()).isEqualByComparingTo("600.00");
        assertThat(bobPreview.path("moneyChange").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(effects(bobPreview.path("privateEffects"))).containsEntry(bobAlice, new BigDecimal("-600.00"));
        String bobAck = acceptExpense(bob, expenseId, "bob-projection", bobRequest);
        assertThat(acceptExpense(bob, expenseId, "bob-projection", bobRequest)).isEqualTo(bobAck);

        assertThat(balance(aliceMoney)).isEqualByComparingTo("1000.00");
        assertThat(balance(aliceBob)).isEqualByComparingTo("600.00");
        assertThat(balance(bobMoney)).isEqualByComparingTo("1000.00");
        assertThat(balance(bobAlice)).isEqualByComparingTo("-600.00");
        assertThat(projectionExpense(alice.user().getId(), expenseId)).isEqualByComparingTo("400.00");
        assertThat(projectionExpense(bob.user().getId(), expenseId)).isEqualByComparingTo("600.00");
        assertThat(count("group_financial_events")).isEqualTo(groupEvents);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM personal_group_projection_postings "
                + "WHERE source_kind='EXPENSE' AND source_id=?", Integer.class, expenseId)).isEqualTo(2);
    }

    @Test
    void failedExplicitPrivatePostingRollsBackTheGroupExpense() throws Exception {
        long groupId = createGroup(alice, "Trip", "SHARED_EXPENSES");
        long aliceMembership = myMembership(alice, groupId);
        long bobMembership = join(bob, createLink(alice, groupId));
        long aliceBob = account(alice, "Bob", "PERSON", null, "0.00");
        long food = category(alice, "Food");
        long missingAccount = 999999999L;
        Map<String, Object> body = GroupExpenseTests.expense(groupRevision(groupId), "100.00", "EXACT",
                List.of(Map.of("membershipId", bobMembership, "amount", new BigDecimal("100.00"))));
        body.put("myPersonalPosting", Map.of(
                "moneyAccountId", missingAccount,
                "expenseCategoryId", food,
                "partyMappings", List.of(memberMapping(bobMembership, aliceBob))));

        send(post(GROUPS + "/" + groupId + "/expenses"), alice, "atomic-expense", body)
                .andExpect(status().isNotFound());

        assertThat(count("group_expenses")).isZero();
        assertThat(count("group_financial_events")).isZero();
        assertThat(count("personal_group_projection_heads")).isZero();
        assertThat(count("personal_group_projection_postings")).isZero();
        assertThat(count("personal_group_party_mappings")).isZero();
    }

    @Test
    void businessClaimLinkCreatesOnlyTheClaimantsPrivateReceivable() throws Exception {
        long groupId = createGroup(alice, "Studio", "BUSINESS_EXPENSES");
        join(bob, createLink(alice, groupId));
        long businessPerson = account(bob, "Studio", "PERSON", null, "0.00");
        Map<String, Object> businessMapping = Map.of(
                "partyKind", "BUSINESS",
                "personAccountId", businessPerson);
        Map<String, Object> privatePosting = Map.of("partyMappings", List.of(businessMapping));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("expectedGroupRevision", groupRevision(groupId));
        body.put("amount", new BigDecimal("1000.00"));
        body.put("transactionDate", "2026-01-10");
        body.put("description", "Supplies");
        body.put("myPersonalPosting", privatePosting);

        var response = send(post(GROUPS + "/" + groupId + "/expenses"), bob, "business-claim", body)
                .andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);
        long expenseId = mapper.readTree(response.getContentAsString()).path("data").path("resourceId").longValue();

        assertThat(balance(businessPerson)).isEqualByComparingTo("1000.00");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM personal_group_projection_expenses p "
                + "JOIN personal_group_projection_heads h ON h.id=p.projection_head_id "
                + "WHERE h.user_id=? AND h.source_id=?", Integer.class, bob.user().getId(), expenseId)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM personal_group_projection_postings "
                + "WHERE user_id=? AND source_kind='EXPENSE' AND source_id=?", Integer.class,
                bob.user().getId(), expenseId)).isEqualTo(1);
    }

    private String acceptExpense(Actor actor, long expenseId, String key, Map<String, Object> request) throws Exception {
        var response = send(post(PROJECTIONS + "/expenses/" + expenseId + "/accept"), actor, key, request)
                .andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        return response.getContentAsString();
    }

    private Map<String, Object> projectionRequest(long sourceRevision, Long projectionRevision, String mode,
            Long categoryId, Long moneyAccountId, List<Map<String, Object>> mappings) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("expectedSourceRevision", sourceRevision);
        request.put("expectedProjectionRevision", projectionRevision);
        request.put("mode", mode);
        if (categoryId != null) request.put("expenseCategoryId", categoryId);
        if (moneyAccountId != null) request.put("moneyAccountId", moneyAccountId);
        request.put("partyMappings", mappings);
        return request;
    }

    private Map<String, Object> memberMapping(long membershipId, long personAccountId) {
        return Map.of("partyKind", "MEMBER", "membershipId", membershipId, "personAccountId", personAccountId);
    }

    private Map<Long, BigDecimal> effects(JsonNode values) {
        Map<Long, BigDecimal> result = new LinkedHashMap<>();
        values.forEach(item -> result.put(item.path("accountId").longValue(), item.path("change").decimalValue()));
        return result;
    }

    private long createGroup(Actor owner, String name, String type) throws Exception {
        return data(send(post(GROUPS), owner, "group-" + UUID.randomUUID(),
                Map.of("name", name, "type", type, "currency", "INR")).andExpect(status().isCreated()))
                .path("id").longValue();
    }

    private String createLink(Actor manager, long groupId) throws Exception {
        return data(send(post(GROUPS + "/" + groupId + "/invite-links"), manager, null,
                Map.of("expectedGroupRevision", groupRevision(groupId),
                        "clientRequestId", UUID.randomUUID().toString())).andExpect(status().isCreated()))
                .path("code").stringValue();
    }

    private long join(Actor actor, String code) throws Exception {
        return data(send(post("/api/v1/group-invite-links/accept"), actor, null, Map.of("code", code))
                .andExpect(status().isOk())).path("group").path("myMembership").path("id").longValue();
    }

    private long myMembership(Actor actor, long groupId) throws Exception {
        return data(mvc.perform(get(GROUPS + "/" + groupId).header("Authorization", actor.bearer()))
                .andExpect(status().isOk())).path("myMembership").path("id").longValue();
    }

    private long account(Actor actor, String name, String group, String type, String openingBalance) throws Exception {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("name", name);
        request.put("accountGroup", group);
        if (type != null) request.put("accountType", type);
        request.put("openingBalance", new BigDecimal(openingBalance));
        return data(send(post("/api/v1/accounts"), actor, null, request).andExpect(status().isCreated()))
                .path("id").longValue();
    }

    private long category(Actor actor, String name) throws Exception {
        return data(send(post("/api/v1/categories"), actor, null, Map.of("name", name, "type", "EXPENSE"))
                .andExpect(status().isCreated())).path("id").longValue();
    }

    private Actor actor(String username) throws Exception {
        User user = GroupIdentityTestSupport.createUser(users, passwords, "+91987654%04d".formatted(phone++));
        Actor actor = new Actor(user, "Bearer " + jwt.createAccessToken(user.getId()));
        send(post("/api/v1/users/me/group-identity"), actor, null, Map.of("username", username))
                .andExpect(status().isCreated());
        return actor;
    }

    private ResultActions send(MockHttpServletRequestBuilder request, Actor actor, String key, Object body)
            throws Exception {
        request.header("Authorization", actor.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(body));
        if (key != null) request.header("Idempotency-Key", key);
        return mvc.perform(request);
    }

    private JsonNode data(ResultActions result) throws Exception {
        return mapper.readerFor(JsonNode.class).with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .<JsonNode>readValue(result.andReturn().getResponse().getContentAsString()).path("data");
    }

    private long groupRevision(long groupId) {
        return jdbc.queryForObject("SELECT revision FROM expense_groups WHERE id=?", Long.class, groupId);
    }

    private BigDecimal balance(long accountId) {
        return jdbc.queryForObject("SELECT opening_balance + COALESCE((SELECT SUM(signed_amount) "
                + "FROM account_entries WHERE account_id=?), 0) FROM accounts WHERE id=?",
                BigDecimal.class, accountId, accountId);
    }

    private BigDecimal projectionExpense(long userId, long expenseId) {
        return jdbc.queryForObject("SELECT amount FROM personal_group_projection_expenses p "
                + "JOIN personal_group_projection_heads h ON h.id=p.projection_head_id "
                + "WHERE h.user_id=? AND h.source_id=?", BigDecimal.class, userId, expenseId);
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }
}
