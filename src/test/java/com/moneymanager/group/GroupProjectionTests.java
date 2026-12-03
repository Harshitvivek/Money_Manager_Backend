package com.moneymanager.group;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mockingDetails;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moneymanager.security.JwtService;
import com.moneymanager.group.service.GroupProjectionService;
import com.moneymanager.user.GroupIdentityTestSupport;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.YearMonth;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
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
    @MockitoSpyBean private JdbcTemplate jdbc;
    @Autowired private GroupProjectionService projections;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwords;
    @Autowired private JwtService jwt;
    @Autowired private Clock dashboardClock;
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
        JsonNode aliceItem = data(mvc.perform(get(PROJECTIONS + "/expenses/" + expenseId)
                .header("Authorization", alice.bearer())).andExpect(status().isOk()));
        JsonNode bobItem = data(mvc.perform(get(PROJECTIONS + "/expenses/" + expenseId)
                .header("Authorization", bob.bearer())).andExpect(status().isOk()));
        assertThat(aliceItem.path("state").stringValue()).isEqualTo("CURRENT");
        assertThat(aliceItem.path("transactionIds").size()).isPositive();
        assertThat(bobItem.path("state").stringValue()).isEqualTo("NOT_TRACKING");
        assertThat(bobItem.path("transactionIds").size()).isZero();
        Actor outsider = actor("outsider");
        mvc.perform(get(PROJECTIONS + "/expenses/" + expenseId).header("Authorization", outsider.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").hasJsonPath())
                .andExpect(jsonPath("$.data").doesNotExist());

        Map<String, Object> bobRequest = projectionRequest(0, null, "PARTICIPANT_SHARE", bobFood, null,
                List.of(memberMapping(aliceMembership, bobAlice)));
        JsonNode bobPreview = data(send(post(PROJECTIONS + "/expenses/" + expenseId + "/preview"), bob, null,
                bobRequest).andExpect(status().isOk()));
        assertThat(bobPreview.path("expenseAmount").decimalValue()).isEqualByComparingTo("600.00");
        assertThat(bobPreview.path("moneyChange").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(effects(bobPreview.path("privateEffects"))).containsEntry(bobAlice, new BigDecimal("-600.00"));
        String bobAck = acceptExpense(bob, expenseId, "bob-projection", bobRequest);
        assertThat(acceptExpense(bob, expenseId, "bob-projection", bobRequest)).isEqualTo(bobAck);
        bobItem = data(mvc.perform(get(PROJECTIONS + "/expenses/" + expenseId)
                .header("Authorization", bob.bearer())).andExpect(status().isOk()));
        assertThat(bobItem.path("transactionIds").toString()).isNotEqualTo(aliceItem.path("transactionIds").toString());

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
    void inlineExpensePreviewAndRetryArePrivateAndDoNotWriteBeforePosting() throws Exception {
        long group = createGroup(alice, "Trip", "SHARED_EXPENSES");
        long a = myMembership(alice, group);
        long b = join(bob, createLink(alice, group));
        long money = account(alice, "Money", "MONEY", "CASH", "2000.00");
        long person = account(alice, "Private counterparty", "PERSON", null, "0.00");
        long food = category(alice, "Private category");
        Map<String, Object> body = GroupExpenseTests.expense(groupRevision(group), "1000.00", "EXACT",
                List.of(Map.of("membershipId", a, "amount", new BigDecimal("400.00")),
                        Map.of("membershipId", b, "amount", new BigDecimal("600.00"))));
        body.put("myPersonalPosting", Map.of("moneyAccountId", money, "expenseCategoryId", food,
                "partyMappings", List.of(memberMapping(b, person))));
        JsonNode preview = data(send(post(PROJECTIONS + "/draft-expenses/" + group + "/preview"), alice, null, body)
                .andExpect(status().isOk()));
        assertThat(preview.path("expenseAmount").decimalValue()).isEqualByComparingTo("400.00");
        assertThat(preview.path("moneyChange").decimalValue()).isEqualByComparingTo("-1000.00");
        assertThat(effects(preview.path("privateEffects"))).containsEntry(person, new BigDecimal("600.00"));
        assertThat(count("personal_group_party_mappings")).isZero();
        assertThat(count("group_expenses")).isZero();
        send(post(PROJECTIONS + "/draft-expenses/" + group + "/preview"), bob, null, body)
                .andExpect(status().is4xxClientError());
        var first = send(post(GROUPS + "/" + group + "/expenses"), alice, "inline-shared", body)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        var retry = send(post(GROUPS + "/" + group + "/expenses"), alice, "inline-shared", body)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        assertThat(retry).isEqualTo(first);
        long expense = mapper.readTree(first).path("data").path("resourceId").longValue();
        assertThat(balance(money)).isEqualByComparingTo("1000.00");
        assertThat(balance(person)).isEqualByComparingTo("600.00");
        assertThat(projectionExpense(alice.user().getId(), expense)).isEqualByComparingTo("400.00");
        assertThat(count("personal_group_projection_postings")).isEqualTo(1);
        String otherView = mvc.perform(get(GROUPS + "/" + group + "/expenses/" + expense)
                .header("Authorization", bob.bearer())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(otherView).doesNotContain("Private counterparty", "Private category", "moneyAccountId", "partyMappings");
        Map<String, Object> changed = new LinkedHashMap<>(body);
        changed.put("description", "Changed");
        send(post(GROUPS + "/" + group + "/expenses"), alice, "inline-shared", changed)
                .andExpect(status().isConflict());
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
        long insufficient = account(alice, "Small money", "MONEY", "CASH", "50.00");
        body.put("myPersonalPosting", Map.of("moneyAccountId", insufficient,
                "partyMappings", List.of(memberMapping(bobMembership, aliceBob))));
        send(post(PROJECTIONS + "/draft-expenses/" + groupId + "/preview"), alice, null, body)
                .andExpect(status().isConflict());
        send(post(GROUPS + "/" + groupId + "/expenses"), alice, "insufficient-expense", body)
                .andExpect(status().isConflict());
        assertThat(balance(insufficient)).isEqualByComparingTo("50.00");
        assertThat(count("group_expenses")).isZero();
        assertThat(count("personal_group_party_mappings")).isZero();
        body.put("myPersonalPosting", Map.of("moneyAccountId", aliceBob,
                "partyMappings", List.of(memberMapping(bobMembership, aliceBob))));
        send(post(GROUPS + "/" + groupId + "/expenses"), alice, "not-money", body)
                .andExpect(status().isBadRequest());
        assertThat(count("group_expenses")).isZero();
    }

    @Test
    void businessClaimLinkCreatesOnlyTheClaimantsPrivateReceivable() throws Exception {
        long groupId = createGroup(alice, "Studio", "BUSINESS_EXPENSES");
        join(bob, createLink(alice, groupId));
        long businessPerson = account(bob, "Studio", "PERSON", null, "0.00");
        long money = account(bob, "Claim money", "MONEY", "CASH", "1500.00");
        Map<String, Object> businessMapping = Map.of(
                "partyKind", "BUSINESS",
                "personAccountId", businessPerson);
        Map<String, Object> privatePosting = Map.of("moneyAccountId", money, "partyMappings", List.of(businessMapping));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("expectedGroupRevision", groupRevision(groupId));
        body.put("amount", new BigDecimal("1000.00"));
        body.put("transactionDate", "2026-01-10");
        body.put("description", "Supplies");
        body.put("myPersonalPosting", privatePosting);

        JsonNode preview = data(send(post(PROJECTIONS + "/draft-expenses/" + groupId + "/preview"), bob, null, body)
                .andExpect(status().isOk()));
        assertThat(preview.path("expenseAmount").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(preview.path("moneyChange").decimalValue()).isEqualByComparingTo("-1000.00");
        assertThat(effects(preview.path("privateEffects"))).containsEntry(businessPerson, new BigDecimal("1000.00"));
        assertThat(count("personal_group_party_mappings")).isZero();

        var response = send(post(GROUPS + "/" + groupId + "/expenses"), bob, "business-claim", body)
                .andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);
        long expenseId = mapper.readTree(response.getContentAsString()).path("data").path("resourceId").longValue();

        assertThat(balance(businessPerson)).isEqualByComparingTo("1000.00");
        assertThat(balance(money)).isEqualByComparingTo("500.00");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM personal_group_projection_expenses p "
                + "JOIN personal_group_projection_heads h ON h.id=p.projection_head_id "
                + "WHERE h.user_id=? AND h.source_id=?", Integer.class, bob.user().getId(), expenseId)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM personal_group_projection_postings "
                + "WHERE user_id=? AND source_kind='EXPENSE' AND source_id=?", Integer.class,
                bob.user().getId(), expenseId)).isEqualTo(1);
        jdbc.update("""
                INSERT INTO personal_group_projection_expenses
                  (projection_head_id, user_id, snapshot_id, category_id, amount, expense_date)
                SELECT h.id, h.user_id, s.id, NULL, 0, s.transaction_date
                FROM personal_group_projection_heads h
                JOIN personal_group_projection_snapshots s ON s.projection_head_id=h.id
                WHERE h.user_id=? AND h.source_kind='EXPENSE' AND h.source_id=?
                """, bob.user().getId(), expenseId);
        assertPersonalReports(bob, YearMonth.of(2026, 1), null, "0.00", 0);
    }

    @Test
    void compensationPreviewAndRetryApplyOnceAndLateReceiptImportDoesNotApplyAgain() throws Exception {
        long group = createGroup(alice, "Trip", "SHARED_EXPENSES");
        long a = myMembership(alice, group);
        long b = join(bob, createLink(alice, group));
        Actor carol = actor("carol");
        join(carol, createLink(alice, group));
        long aliceMoney = account(alice, "Alice cash", "MONEY", "CASH", "2000.00");
        long alicePerson = account(alice, "Alice counterparty", "PERSON", null, "0.00");
        long aliceFood = category(alice, "Alice food");
        long bobMoney = account(bob, "Bob cash", "MONEY", "CASH", "1000.00");
        long bobPerson = account(bob, "Bob counterparty", "PERSON", null, "0.00");
        long bobFood = category(bob, "Bob food");
        Map<String, Object> body = GroupExpenseTests.expense(groupRevision(group), "1000.00", "EXACT",
                List.of(Map.of("membershipId", a, "amount", new BigDecimal("400.00")),
                        Map.of("membershipId", b, "amount", new BigDecimal("600.00"))));
        body.put("myPersonalPosting", Map.of("moneyAccountId", aliceMoney, "expenseCategoryId", aliceFood,
                "partyMappings", List.of(memberMapping(b, alicePerson))));
        long expense = data(send(post(GROUPS + "/" + group + "/expenses"), alice, "comp-expense", body)
                .andExpect(status().isCreated())).path("resourceId").longValue();
        acceptExpense(bob, expense, "bob-share", projectionRequest(0, null, "PARTICIPANT_SHARE", bobFood, null,
                List.of(memberMapping(a, bobPerson))));
        long position = jdbc.queryForObject("SELECT id FROM group_positions WHERE group_id=?", Long.class, group);
        long revision = jdbc.queryForObject("SELECT revision FROM group_positions WHERE id=?", Long.class, position);
        long settlement = data(send(post(GROUPS + "/" + group + "/settlements"), bob, "comp-propose-settlement",
                Map.of("positionId", position, "expectedPositionRevision", revision, "debtorMembershipId", b,
                        "creditorMembershipId", a, "amount", new BigDecimal("300.00"),
                        "transactionDate", "2026-01-11")).andExpect(status().isCreated()))
                .path("resourceId").longValue();
        long receipt = data(send(post(GROUPS + "/" + group + "/settlements/" + settlement + "/confirm"), alice,
                "comp-confirm-settlement", Map.of("expectedRevision", 0, "expectedPositionRevision", revision))
                .andExpect(status().isOk())).path("receiptId").longValue();
        Map<String, Object> aliceReceipt = settlementRequest(0, null, 0, aliceMoney, b, alicePerson);
        send(post(PROJECTIONS + "/settlements/" + receipt + "/accept"), alice, "alice-receipt", aliceReceipt)
                .andExpect(status().isOk());
        long compensation = data(send(post(GROUPS + "/" + group + "/settlements/" + settlement + "/compensations"),
                alice, "comp-propose", Map.of("expectedReceiptRevision", 0, "amount", new BigDecimal("100.00"),
                        "transactionDate", "2026-01-12", "reason", "Correct payment"))
                .andExpect(status().isCreated())).path("resourceId").longValue();
        send(post(GROUPS + "/" + group + "/settlement-compensations/" + compensation + "/confirm"), bob,
                "comp-confirm", Map.of("expectedRevision", 0, "expectedReceiptRevision", 0))
                .andExpect(status().isOk());
        long compRevision = jdbc.queryForObject("SELECT revision FROM group_settlement_compensations WHERE id=?",
                Long.class, compensation);
        Map<String, Object> aliceComp = settlementRequest(compRevision, 0L, 1, aliceMoney, b, alicePerson);
        String path = PROJECTIONS + "/settlement-compensations/" + compensation;
        JsonNode preview = data(send(post(path + "/preview"), alice, null, aliceComp).andExpect(status().isOk()));
        assertThat(preview.path("moneyChange").decimalValue()).isEqualByComparingTo("-100.00");
        assertThat(effects(preview.path("privateEffects"))).containsEntry(alicePerson, new BigDecimal("100.00"));
        send(post(path + "/preview"), carol, null, aliceComp).andExpect(status().isForbidden());
        assertThat(compensationItem(alice, compensation).path("state").stringValue()).isEqualTo("REVIEW_REQUIRED");
        var first = send(post(path + "/accept"), alice, "alice-comp", aliceComp).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        var retry = send(post(path + "/accept"), alice, "alice-comp", aliceComp).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(retry).isEqualTo(first);
        assertThat(balance(aliceMoney)).isEqualByComparingTo("1200.00");
        assertThat(balance(alicePerson)).isEqualByComparingTo("400.00");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM personal_group_projection_postings WHERE user_id=? "
                + "AND component_kind='COMPENSATION' AND component_id=?", Integer.class,
                alice.user().getId(), compensation)).isEqualTo(1);

        Map<String, Object> bobReceipt = settlementRequest(0, null, 1, bobMoney, a, bobPerson);
        JsonNode late = data(send(post(PROJECTIONS + "/settlements/" + receipt + "/preview"), bob, null, bobReceipt)
                .andExpect(status().isOk()));
        assertThat(late.path("moneyChange").decimalValue()).isEqualByComparingTo("-200.00");
        send(post(PROJECTIONS + "/settlements/" + receipt + "/accept"), bob, "bob-late-receipt", bobReceipt)
                .andExpect(status().isOk());
        assertThat(balance(bobMoney)).isEqualByComparingTo("800.00");
        assertThat(balance(bobPerson)).isEqualByComparingTo("-400.00");
        JsonNode incorporated = compensationItem(bob, compensation);
        assertThat(incorporated.path("state").stringValue()).isEqualTo("CURRENT");
        assertThat(incorporated.path("pendingItems").get(0).path("status").stringValue()).isEqualTo("ACCEPTED");
        JsonNode current = data(mvc.perform(get(PROJECTIONS).param("groupId", String.valueOf(group))
                .param("state", "CURRENT").header("Authorization", bob.bearer())).andExpect(status().isOk()));
        List<String> currentSources = new java.util.ArrayList<>();
        current.path("items").forEach(row -> {
            assertThat(row.path("state").stringValue()).isEqualTo("CURRENT");
            currentSources.add(row.path("sourceKind").stringValue() + ":" + row.path("sourceId").longValue());
        });
        assertThat(currentSources).contains("SETTLEMENT:" + receipt, "COMPENSATION:" + compensation);
        assertThat(current.path("totalElements").longValue()).isEqualTo(currentSources.size());
        Map<String, Object> bobComp = settlementRequest(compRevision, 0L, 1, bobMoney, a, bobPerson);
        send(post(path + "/preview"), bob, null, bobComp).andExpect(status().isConflict());
        send(post(path + "/accept"), bob, "bob-duplicate-comp", bobComp).andExpect(status().isConflict());
        assertThat(balance(bobMoney)).isEqualByComparingTo("800.00");
        assertThat(balance(bobPerson)).isEqualByComparingTo("-400.00");
        JsonNode balances = data(mvc.perform(get(GROUPS + "/" + group + "/balances")
                .header("Authorization", alice.bearer())).andExpect(status().isOk()));
        assertThat(balances.path("totalExpense").decimalValue()).isEqualByComparingTo("1000.00");
        JsonNode positions = data(mvc.perform(get(GROUPS + "/" + group + "/positions")
                .param("membershipId", String.valueOf(a)).header("Authorization", alice.bearer()))
                .andExpect(status().isOk()));
        assertThat(positions.path("items").get(0).path("amount").decimalValue()).isEqualByComparingTo("400.00");
        JsonNode source = data(mvc.perform(get(PROJECTIONS + "/settlements/" + receipt + "/source")
                .header("Authorization", bob.bearer())).andExpect(status().isOk()));
        assertThat(source.path("groupId").longValue()).isEqualTo(group);
        assertThat(source.path("settlementId").longValue()).isEqualTo(settlement);
        mvc.perform(get(PROJECTIONS + "/settlements/" + receipt + "/source")
                .header("Authorization", carol.bearer())).andExpect(status().isNotFound());
        long memberRevision = jdbc.queryForObject("SELECT revision FROM group_memberships WHERE id=?", Long.class, b);
        send(post(GROUPS + "/" + group + "/members/" + b + "/remove"), alice, null,
                Map.of("expectedGroupRevision", groupRevision(group), "expectedMemberRevision", memberRevision))
                .andExpect(status().isOk());
        mvc.perform(get(PROJECTIONS + "/settlements/" + receipt + "/source")
                .header("Authorization", bob.bearer())).andExpect(status().isOk());
        mvc.perform(get(GROUPS + "/" + group + "/settlements/" + settlement)
                .header("Authorization", bob.bearer())).andExpect(status().isOk());
        assertThat(compensationItem(bob, compensation).path("state").stringValue()).isEqualTo("CURRENT");
    }

    @Test
    void backlogPagesResolvedSourcesAndBatchesTheirHistory() throws Exception {
        long group = createGroup(alice, "Backlog", "SHARED_EXPENSES");
        long a = myMembership(alice, group);
        long b = join(bob, createLink(alice, group));
        long person = account(bob, "Alice", "PERSON", null, "0.00");
        long food = category(bob, "Food");
        Map<String, Object> initial = GroupExpenseTests.expense(groupRevision(group), "10.00", "EXACT",
                List.of(Map.of("membershipId", a, "amount", new BigDecimal("5.00")),
                        Map.of("membershipId", b, "amount", new BigDecimal("5.00"))));
        long expense = data(send(post(GROUPS + "/" + group + "/expenses"), alice, "backlog-original", initial)
                .andExpect(status().isCreated())).path("resourceId").longValue();
        acceptExpense(bob, expense, "backlog-import", projectionRequest(0, null, "PARTICIPANT_SHARE", food, null,
                List.of(memberMapping(a, person))));
        for (int revision = 0; revision < 2; revision++) {
            Map<String, Object> replacement = GroupExpenseTests.expense(groupRevision(group), "10.00", "EXACT",
                    List.of(Map.of("membershipId", a, "amount", new BigDecimal(revision == 0 ? "4.00" : "3.00")),
                            Map.of("membershipId", b, "amount", new BigDecimal(revision == 0 ? "6.00" : "7.00"))));
            replacement.remove("expectedGroupRevision");
            send(post(GROUPS + "/" + group + "/expenses/" + expense + "/corrections"), alice,
                    "backlog-correction-" + revision, Map.of("expectedGroupRevision", groupRevision(group),
                            "expectedRevision", revision, "reason", "Correct share", "replacement", replacement))
                    .andExpect(status().isOk());
        }
        for (int i = 0; i < 19; i++) {
            Map<String, Object> body = GroupExpenseTests.expense(groupRevision(group), "10.00", "EXACT",
                    List.of(Map.of("membershipId", a, "amount", new BigDecimal("5.00")),
                            Map.of("membershipId", b, "amount", new BigDecimal("5.00"))));
            send(post(GROUPS + "/" + group + "/expenses"), alice, "backlog-extra-" + i, body)
                    .andExpect(status().isCreated());
        }
        JsonNode review = data(mvc.perform(get(PROJECTIONS).param("groupId", String.valueOf(group))
                .param("state", "REVIEW_REQUIRED").header("Authorization", bob.bearer()))
                .andExpect(status().isOk()));
        assertThat(review.path("totalElements").longValue()).isEqualTo(1);
        JsonNode item = review.path("items").get(0);
        assertThat(item.has("groupName")).isFalse();
        assertThat(item.has("sourceLabel")).isFalse();
        assertThat(item.path("sourceId").longValue()).isEqualTo(expense);
        assertThat(item.path("acceptedSourceRevision").longValue()).isZero();
        assertThat(item.path("latestSourceRevision").longValue()).isEqualTo(2);
        assertThat(item.path("pendingItems").size()).isEqualTo(3);
        assertThat(item.path("transactionIds").size()).isEqualTo(1);
        JsonNode labelled = data(mvc.perform(get(PROJECTIONS).param("groupId", String.valueOf(group))
                .param("state", "REVIEW_REQUIRED").param("includeSourceLabels", "true")
                .header("Authorization", bob.bearer())).andExpect(status().isOk())).path("items").get(0);
        assertThat(labelled.path("groupName").stringValue()).isEqualTo("Backlog");
        assertThat(labelled.path("sourceLabel").stringValue()).startsWith("Shared expense: ");
        JsonNode untracked = data(mvc.perform(get(PROJECTIONS).param("groupId", String.valueOf(group))
                .param("state", "NOT_TRACKING").header("Authorization", bob.bearer()))
                .andExpect(status().isOk()));
        assertThat(untracked.path("totalElements").longValue()).isEqualTo(19);
        untracked.path("items").forEach(row -> assertThat(row.path("state").stringValue()).isEqualTo("NOT_TRACKING"));
        assertThat(data(mvc.perform(get(PROJECTIONS).param("state", "CURRENT")
                .header("Authorization", bob.bearer())).andExpect(status().isOk()))
                .path("totalElements").longValue()).isZero();
        jdbc.update("UPDATE personal_group_projection_heads SET state='AWAITING_ACCOUNT' WHERE user_id=? "
                + "AND source_kind='EXPENSE' AND source_id=?", bob.user().getId(), expense);
        JsonNode awaiting = data(mvc.perform(get(PROJECTIONS).param("state", "AWAITING_ACCOUNT")
                .header("Authorization", bob.bearer())).andExpect(status().isOk()));
        assertThat(awaiting.path("totalElements").longValue()).isEqualTo(1);
        assertThat(awaiting.path("items").get(0).path("state").stringValue()).isEqualTo("AWAITING_ACCOUNT");

        var seen = new HashSet<Long>();
        for (int page = 0; page < 7; page++) {
            JsonNode result = data(mvc.perform(get(PROJECTIONS).param("groupId", String.valueOf(group))
                    .param("page", String.valueOf(page)).param("size", "3").header("Authorization", bob.bearer()))
                    .andExpect(status().isOk()));
            assertThat(result.path("totalElements").longValue()).isEqualTo(20);
            result.path("items").forEach(row -> assertThat(seen.add(row.path("sourceId").longValue())).isTrue());
        }
        assertThat(seen).hasSize(20);

        clearInvocations(jdbc);
        assertThat(projections.list(bob.user().getId(), group, null, 0, 1, true).items()).hasSize(1);
        long one = sqlCalls();
        clearInvocations(jdbc);
        assertThat(projections.list(bob.user().getId(), group, null, 0, 20, true).items()).hasSize(20);
        long twenty = sqlCalls();
        assertThat(one).isGreaterThan(0);
        assertThat(twenty).isEqualTo(one);
        System.out.printf("Reconciliation JdbcTemplate query calls: 1 row=%d, 20 rows=%d%n", one, twenty);

        Actor outsider = actor("outsider");
        mvc.perform(get(PROJECTIONS).param("groupId", String.valueOf(group))
                .header("Authorization", outsider.bearer())).andExpect(status().isNotFound());
        long memberRevision = jdbc.queryForObject("SELECT revision FROM group_memberships WHERE id=?", Long.class, b);
        send(post(GROUPS + "/" + group + "/members/" + b + "/remove"), alice, null,
                Map.of("expectedGroupRevision", groupRevision(group), "expectedMemberRevision", memberRevision))
                .andExpect(status().isOk());
        JsonNode former = data(mvc.perform(get(PROJECTIONS).param("groupId", String.valueOf(group))
                .header("Authorization", bob.bearer())).andExpect(status().isOk()));
        assertThat(former.path("totalElements").longValue()).isEqualTo(20);
    }

    private long sqlCalls() {
        return mockingDetails(jdbc).getInvocations().stream()
                .filter(call -> (call.getMethod().getName().equals("query")
                        || call.getMethod().getName().equals("queryForObject"))
                        && call.getArguments().length > 0 && call.getArguments()[0] instanceof String)
                .count();
    }

    private JsonNode compensationItem(Actor actor, long compensation) throws Exception {
        JsonNode page = data(mvc.perform(get(PROJECTIONS).header("Authorization", actor.bearer()))
                .andExpect(status().isOk()));
        for (JsonNode item : page.path("items")) {
            if ("COMPENSATION".equals(item.path("sourceKind").stringValue())
                    && item.path("sourceId").longValue() == compensation) return item;
        }
        throw new AssertionError("Missing compensation reconciliation item");
    }

    private Map<String, Object> settlementRequest(long source, Long projection, long receiptRevision,
            long money, long member, long person) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("expectedSourceRevision", source);
        request.put("expectedProjectionRevision", projection);
        request.put("expectedReceiptRevision", receiptRevision);
        request.put("moneyAccountId", money);
        request.put("partyMappings", List.of(memberMapping(member, person)));
        return request;
    }

    @Test
    void sharedExpenseReportCorrectionThenSettlement() throws Exception {
        YearMonth month = YearMonth.now(dashboardClock);
        long group = createGroup(alice, "Trip", "SHARED_EXPENSES");
        long a = myMembership(alice, group);
        long b = join(bob, createLink(alice, group));
        long money = account(alice, "Bank", "MONEY", "BANK", "2000.00");
        long person = account(alice, "Bob", "PERSON", null, "0.00");
        long food = category(alice, "Food");
        Map<String, Object> initial = GroupExpenseTests.expense(groupRevision(group), "1000.00", "EXACT",
                List.of(Map.of("membershipId", a, "amount", new BigDecimal("400.00")),
                        Map.of("membershipId", b, "amount", new BigDecimal("600.00"))));
        initial.put("transactionDate", month.atDay(1).toString());
        long expense = data(send(post(GROUPS + "/" + group + "/expenses"), alice, "flow-expense", initial)
                .andExpect(status().isCreated())).path("resourceId").longValue();
        acceptExpense(alice, expense, "flow-import", projectionRequest(0, null, "PAYER_LINKED", food, money,
                List.of(memberMapping(b, person))));
        assertPersonalReports(alice, month, food, "400.00", 1);
        Map<String, Object> replacement = GroupExpenseTests.expense(groupRevision(group), "1000.00", "EXACT",
                List.of(Map.of("membershipId", a, "amount", new BigDecimal("300.00")),
                        Map.of("membershipId", b, "amount", new BigDecimal("700.00"))));
        replacement.remove("expectedGroupRevision");
        replacement.put("transactionDate", month.atDay(1).toString());
        send(post(GROUPS + "/" + group + "/expenses/" + expense + "/corrections"), alice, "flow-correction",
                Map.of("expectedGroupRevision", groupRevision(group), "expectedRevision", 0,
                        "reason", "Correct share", "replacement", replacement,
                        "myPersonalPosting", Map.of("moneyAccountId", money, "expenseCategoryId", food,
                                "partyMappings", List.of(memberMapping(b, person)))))
                .andExpect(status().isOk());
        assertPersonalReports(alice, month, food, "300.00", 1);
        assertThat(balance(money)).isEqualByComparingTo("1000.00");
        assertThat(balance(person)).isEqualByComparingTo("700.00");
        long position = jdbc.queryForObject("SELECT id FROM group_positions WHERE group_id=?", Long.class, group);
        long revision = jdbc.queryForObject("SELECT revision FROM group_positions WHERE id=?", Long.class, position);
        long settlement = data(send(post(GROUPS + "/" + group + "/settlements"), bob, "flow-propose",
                Map.of("positionId", position, "expectedPositionRevision", revision, "debtorMembershipId", b,
                        "creditorMembershipId", a, "amount", new BigDecimal("100.00"),
                        "transactionDate", month.atDay(2).toString())).andExpect(status().isCreated()))
                .path("resourceId").longValue();
        long receipt = data(send(post(GROUPS + "/" + group + "/settlements/" + settlement + "/confirm"),
                alice, "flow-confirm", Map.of("expectedRevision", 0, "expectedPositionRevision", revision))
                .andExpect(status().isOk())).path("receiptId").longValue();
        send(post(PROJECTIONS + "/settlements/" + receipt + "/accept"), alice, "flow-receipt",
                settlementRequest(0, null, 0, money, b, person)).andExpect(status().isOk());
        assertThat(balance(money)).isEqualByComparingTo("1100.00");
        assertThat(balance(person)).isEqualByComparingTo("600.00");
        assertPersonalReports(alice, month, food, "300.00", 1);
        jdbc.update("UPDATE group_expense_revisions SET created_at=? WHERE group_id=?",
                java.sql.Timestamp.from(java.time.Instant.parse("2026-01-01T00:00:00Z")), group);
        jdbc.update("UPDATE group_settlement_transitions SET created_at=? WHERE group_id=?",
                java.sql.Timestamp.from(java.time.Instant.parse("2026-01-01T00:00:00Z")), group);
        JsonNode first = data(mvc.perform(get(GROUPS + "/" + group + "/financial-activity")
                .param("size", "2").header("Authorization", alice.bearer())).andExpect(status().isOk()));
        assertThat(first.path("items").size()).isEqualTo(2);
        assertThat(first.path("items").get(0).path("status").stringValue()).isEqualTo("CONFIRMED");
        JsonNode cursor = first.path("next");
        JsonNode second = data(mvc.perform(get(GROUPS + "/" + group + "/financial-activity")
                .param("size", "2").param("beforeTime", cursor.path("time").stringValue())
                .param("beforeSource", cursor.path("source").asText()).param("beforeId", cursor.path("id").asText())
                .header("Authorization", alice.bearer())).andExpect(status().isOk()));
        assertThat(second.path("items").size()).isEqualTo(2);
        assertThat(second.path("items").get(0).path("kind").stringValue()).isEqualTo("CORRECTED");
        assertThat(second.path("items").get(1).path("kind").stringValue()).isEqualTo("CREATED");
        assertThat(second.path("next").isNull()).isTrue();
        mvc.perform(get(GROUPS + "/" + group + "/financial-activity").param("beforeSource", "1")
                .header("Authorization", alice.bearer())).andExpect(status().isBadRequest());
        JsonNode ownBalance = data(mvc.perform(get(GROUPS + "/" + group + "/balances/mine")
                .header("Authorization", alice.bearer())).andExpect(status().isOk()));
        assertThat(ownBalance.path("netOutstanding").decimalValue()).isEqualByComparingTo("600.00");
        JsonNode overview = data(mvc.perform(get(GROUPS + "/overview")
                .header("Authorization", alice.bearer())).andExpect(status().isOk()));
        assertThat(overview.path("items").get(0).path("group").path("id").longValue()).isEqualTo(group);
        assertThat(overview.path("items").get(0).path("netOutstanding").decimalValue()).isEqualByComparingTo("600.00");
        assertThat(overview.path("items").get(0).path("latestActivity").path("kind").stringValue()).isEqualTo("SETTLEMENT");
        Actor outsider = actor("charlie");
        JsonNode outsiderOverview = data(mvc.perform(get(GROUPS + "/overview")
                .header("Authorization", outsider.bearer())).andExpect(status().isOk()));
        assertThat(outsiderOverview.path("items").size()).isZero();
        mvc.perform(get(GROUPS + "/" + group + "/financial-activity")
                .header("Authorization", outsider.bearer())).andExpect(status().isNotFound());
        long memberRevision = jdbc.queryForObject("SELECT revision FROM group_memberships WHERE id=?", Long.class, b);
        send(post(GROUPS + "/" + group + "/members/" + b + "/remove"), alice, null,
                Map.of("expectedGroupRevision", groupRevision(group), "expectedMemberRevision", memberRevision))
                .andExpect(status().isOk());
        JsonNode former = data(mvc.perform(get(GROUPS + "/" + group + "/financial-activity")
                .header("Authorization", bob.bearer())).andExpect(status().isOk()));
        assertThat(former.path("items").size()).isEqualTo(4);
        assertThat(former.path("items").get(2).path("amount").isNull()).isTrue();
        assertThat(former.path("items").get(2).path("myShare").decimalValue()).isEqualByComparingTo("700.00");
        JsonNode formerOverview = data(mvc.perform(get(GROUPS + "/overview")
                .header("Authorization", bob.bearer())).andExpect(status().isOk()));
        assertThat(formerOverview.path("items").get(0).path("netOutstanding").decimalValue()).isEqualByComparingTo("-600.00");
        assertThat(formerOverview.path("items").get(0).path("latestActivity").path("kind").stringValue()).isEqualTo("SETTLEMENT");
        Map<String, Object> privateToActiveMembers = GroupExpenseTests.expense(groupRevision(group), "100.00", "EXACT",
                List.of(Map.of("membershipId", a, "amount", new BigDecimal("100.00"))));
        privateToActiveMembers.put("description", "Later private-to-group expense");
        send(post(GROUPS + "/" + group + "/expenses"), alice, "later-expense", privateToActiveMembers)
                .andExpect(status().isCreated());
        JsonNode formerAfter = data(mvc.perform(get(GROUPS + "/overview")
                .header("Authorization", bob.bearer())).andExpect(status().isOk()));
        assertThat(formerAfter.path("items").get(0).path("latestActivity").path("kind").stringValue()).isEqualTo("SETTLEMENT");
    }

    @Test
    void acceptedExpenseIsCountedOnceAcrossCorrectionsReversalAndSettlements() throws Exception {
        YearMonth month = YearMonth.now(dashboardClock);
        YearMonth nextMonth = month.plusMonths(1);
        long groupId = createGroup(alice, "Trip", "SHARED_EXPENSES");
        long a = myMembership(alice, groupId);
        long b = join(bob, createLink(alice, groupId));
        long money = account(alice, "Bank", "MONEY", "BANK", "2000.00");
        long person = account(alice, "Bob", "PERSON", null, "0.00");
        long food = category(alice, "Food");
        long travel = category(alice, "Travel");
        Map<String, Object> initial = GroupExpenseTests.expense(groupRevision(groupId), "1000.00", "EXACT",
                List.of(Map.of("membershipId", a, "amount", new BigDecimal("400.00")),
                        Map.of("membershipId", b, "amount", new BigDecimal("600.00"))));
        initial.put("transactionDate", month.atDay(1).toString());
        long expenseId = data(send(post(GROUPS + "/" + groupId + "/expenses"), alice, "expense", initial)
                .andExpect(status().isCreated())).path("resourceId").longValue();
        assertPersonalReports(alice, month, null, "0.00", 0);
        acceptExpense(alice, expenseId, "link", projectionRequest(0, null, "PAYER_LINKED", food, money,
                List.of(memberMapping(b, person))));
        assertThat(balance(money)).isEqualByComparingTo("1000.00");
        assertThat(balance(person)).isEqualByComparingTo("600.00");
        assertPersonalReports(alice, month, food, "400.00", 1);
        assertPersonalReports(bob, month, null, "0.00", 0);
        JsonNode summary = data(mvc.perform(get("/api/v1/dashboard/summary")
                .header("Authorization", alice.bearer())).andExpect(status().isOk()));
        assertThat(summary.path("currentPeriodExpenses").decimalValue()).isEqualByComparingTo("400.00");

        Map<String, Object> groupOnly = GroupExpenseTests.expense(groupRevision(groupId), "20.00", "EQUAL",
                List.of(Map.of("membershipId", a)));
        groupOnly.put("transactionDate", month.atDay(1).toString());
        send(post(GROUPS + "/" + groupId + "/expenses"), alice, "group-only", groupOnly)
                .andExpect(status().isCreated());
        assertPersonalReports(alice, month, food, "400.00", 1);

        long position = jdbc.queryForObject("SELECT id FROM group_positions WHERE group_id=?", Long.class, groupId);
        long positionRevision = jdbc.queryForObject("SELECT revision FROM group_positions WHERE id=?", Long.class, position);
        long settlement = data(send(post(GROUPS + "/" + groupId + "/settlements"), bob, "propose",
                Map.of("positionId", position, "expectedPositionRevision", positionRevision,
                        "debtorMembershipId", b, "creditorMembershipId", a, "amount", new BigDecimal("100.00"),
                        "transactionDate", month.atDay(2).toString())).andExpect(status().isCreated()))
                .path("resourceId").longValue();
        long receipt = data(send(post(GROUPS + "/" + groupId + "/settlements/" + settlement + "/confirm"),
                alice, "confirm", Map.of("expectedRevision", 0, "expectedPositionRevision", positionRevision))
                .andExpect(status().isOk())).path("receiptId").longValue();
        Map<String, Object> settlementLink = new LinkedHashMap<>();
        settlementLink.put("expectedSourceRevision", 0);
        settlementLink.put("expectedProjectionRevision", null);
        settlementLink.put("expectedReceiptRevision", 0);
        settlementLink.put("moneyAccountId", money);
        settlementLink.put("partyMappings", List.of(memberMapping(b, person)));
        send(post(PROJECTIONS + "/settlements/" + receipt + "/accept"), alice, "settlement-link", settlementLink)
                .andExpect(status().isOk());
        assertPersonalReports(alice, month, food, "400.00", 1);

        List<Long> transactionIds = jdbc.queryForList("SELECT transaction_id FROM personal_group_projection_postings "
                + "WHERE user_id=? AND transaction_id IS NOT NULL ORDER BY id", Long.class, alice.user().getId());
        assertThat(transactionIds).hasSize(2);
        JsonNode expenseTransaction = data(mvc.perform(get("/api/v1/transactions/" + transactionIds.get(0))
                .header("Authorization", alice.bearer()).header("X-Financial-Contract", "2"))
                .andExpect(status().isOk()));
        assertThat(expenseTransaction.path("groupSource").path("groupId").longValue()).isEqualTo(groupId);
        assertThat(expenseTransaction.path("groupSource").path("sourceId").longValue()).isEqualTo(expenseId);
        assertThat(expenseTransaction.path("groupSource").has("settlementId")).isFalse();
        JsonNode settlementTransaction = data(mvc.perform(get("/api/v1/transactions/" + transactionIds.get(1))
                .header("Authorization", alice.bearer()).header("X-Financial-Contract", "2"))
                .andExpect(status().isOk()));
        assertThat(settlementTransaction.path("groupSource").path("settlementId").longValue()).isEqualTo(settlement);
        mvc.perform(get("/api/v1/transactions/" + transactionIds.get(0))
                .header("Authorization", bob.bearer()).header("X-Financial-Contract", "2"))
                .andExpect(status().isNotFound());

        int entriesBefore = count("account_entries");
        int revisionsBefore = count("transaction_revisions");
        BigDecimal moneyBefore = balance(money);
        BigDecimal personBefore = balance(person);
        for (Long transactionId : transactionIds) {
            jdbc.update("DELETE FROM transaction_dependencies WHERE transaction_id=?", transactionId);
            send(put("/api/v1/transactions/" + transactionId), alice, "generic-edit-" + transactionId,
                    Map.of("type", "EXPENSE", "amount", new BigDecimal("1.00"), "transactionDate",
                            month.atDay(1).toString(), "sourceAccountId", money, "categoryId", food))
                    .andExpect(status().isConflict());
            send(post("/api/v1/transactions/" + transactionId + "/reverse"), alice,
                    "generic-reverse-" + transactionId, Map.of()).andExpect(status().isConflict());
            assertThat(jdbc.queryForObject("SELECT revision FROM financial_transactions WHERE id=?",
                    Integer.class, transactionId)).isZero();
        }
        assertThat(count("account_entries")).isEqualTo(entriesBefore);
        assertThat(count("transaction_revisions")).isEqualTo(revisionsBefore);
        assertThat(balance(money)).isEqualByComparingTo(moneyBefore);
        assertThat(balance(person)).isEqualByComparingTo(personBefore);

        Map<String, Object> replacement = GroupExpenseTests.expense(groupRevision(groupId), "1000.00", "EXACT",
                List.of(Map.of("membershipId", a, "amount", new BigDecimal("300.00")),
                        Map.of("membershipId", b, "amount", new BigDecimal("700.00"))));
        replacement.remove("expectedGroupRevision");
        replacement.put("transactionDate", nextMonth.atDay(1).toString());
        send(post(GROUPS + "/" + groupId + "/expenses/" + expenseId + "/corrections"), alice, "correct",
                Map.of("expectedGroupRevision", groupRevision(groupId), "expectedRevision", 0,
                        "reason", "Correct share and date", "replacement", replacement,
                        "myPersonalPosting", Map.of("moneyAccountId", money, "expenseCategoryId", travel,
                                "partyMappings", List.of(memberMapping(b, person)))))
                .andExpect(status().isOk());
        assertPersonalReports(alice, month, null, "0.00", 0);
        assertPersonalReports(alice, nextMonth, travel, "300.00", 1);
        send(post(GROUPS + "/" + groupId + "/expenses/" + expenseId + "/reverse"), alice, "reverse",
                Map.of("expectedGroupRevision", groupRevision(groupId), "expectedRevision", 1,
                        "reason", "Reversed")).andExpect(status().isOk());
        assertPersonalReports(alice, nextMonth, null, "0.00", 0);
        send(post("/api/v1/transactions"), alice, "ordinary-expense",
                Map.of("type", "EXPENSE", "amount", new BigDecimal("1.00"), "transactionDate",
                        month.atDay(1).toString(), "sourceAccountId", money, "categoryId", food))
                .andExpect(status().isCreated());
        JsonNode mixed = data(mvc.perform(get("/api/v1/transactions")
                .header("Authorization", alice.bearer()).header("X-Financial-Contract", "2"))
                .andExpect(status().isOk()));
        List<String> types = new java.util.ArrayList<>();
        mixed.path("items").forEach(row -> types.add(row.path("type").stringValue()));
        assertThat(types).contains("EXPENSE", "GROUP_EXPENSE", "GROUP_SETTLEMENT");
        mvc.perform(get("/api/v1/transactions").header("Authorization", alice.bearer()))
                .andExpect(status().isConflict());
    }

    private void assertPersonalReports(Actor actor, YearMonth month, Long categoryId, String amount, int count)
            throws Exception {
        String query = "?year=" + month.getYear() + "&month=" + month.getMonthValue();
        JsonNode monthly = data(mvc.perform(get("/api/v1/reports/monthly-summary" + query)
                .header("Authorization", actor.bearer())).andExpect(status().isOk()));
        assertThat(monthly.path("totalExpenses").decimalValue()).isEqualByComparingTo(amount);
        assertThat(monthly.path("transactionCount").intValue()).isEqualTo(count);
        JsonNode dashboard = data(mvc.perform(get("/api/v1/dashboard/monthly-summary" + query)
                .header("Authorization", actor.bearer())).andExpect(status().isOk()));
        assertThat(dashboard.path("expenses").decimalValue()).isEqualByComparingTo(amount);
        JsonNode categoryReport = data(mvc.perform(get("/api/v1/reports/category-summary")
                .param("type", "EXPENSE").param("fromDate", month.atDay(1).toString())
                .param("toDate", month.atEndOfMonth().toString()).header("Authorization", actor.bearer()))
                .andExpect(status().isOk()));
        assertThat(categoryReport.path("totalAmount").decimalValue()).isEqualByComparingTo(amount);
        assertThat(categoryReport.path("categories").size()).isEqualTo(categoryId == null ? 0 : 1);
        if (categoryId != null) {
            JsonNode item = categoryReport.path("categories").get(0);
            assertThat(item.path("categoryId").longValue()).isEqualTo(categoryId);
            assertThat(item.path("transactionCount").intValue()).isEqualTo(count);
        }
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
