package com.moneymanager.group;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moneymanager.security.JwtService;
import com.moneymanager.group.repository.GroupFinancialEventRepository;
import com.moneymanager.group.repository.GroupPositionRepository;
import com.moneymanager.user.GroupIdentityTestSupport;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {"app.groups.lookup-max-requests=200", "app.groups.invite-link-max-requests=200",
        "app.features.group-personal-projection=false", "app.features.group-reports=true"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GroupExpenseTests {
    static final String GROUPS = "/api/v1/groups";
    static final String LINKS = "/api/v1/group-invite-links";
    static final List<String> PERSONAL_TABLES = List.of("financial_transactions", "account_entries",
            "transaction_revisions", "personal_operations", "personal_debt_origins", "personal_reporting_components",
            "repayments");
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwords;
    @Autowired private JwtService jwt;
    @MockitoSpyBean private GroupPositionRepository positionRepository;
    @MockitoSpyBean private GroupFinancialEventRepository eventRepository;
    private int phone = 0;
    private Actor alice;
    private Actor bob;
    private Actor carol;
    private Actor dave;

    record Actor(User user, String bearer) {}

    @BeforeEach
    void setUp() throws Exception {
        GroupIdentityTestSupport.clean(jdbc);
        alice = actor("alice");
        bob = actor("bob");
        carol = actor("carol");
        dave = actor("dave");
    }

    @AfterEach
    void cleanUp() {
        GroupIdentityTestSupport.clean(jdbc);
    }

    // ---------------------------------------------------------------- posting and read models

    @Test
    void postsExactObligationsNetsWithinPairsAndBalancesReconcileToZero() throws Exception {
        long groupId = createGroup(alice, "Trip", "SHARED_EXPENSES");
        String code = createLink(alice, groupId);
        long a = myMembership(alice, groupId);
        long b = join(bob, code);
        long c = join(carol, code);
        long revision = groupRevision(groupId);
        Map<String, Long> before = personalCounts();

        ResultActions created = create(alice, "e1", groupId, expense(revision, "100.00", "EQUAL",
                List.of(Map.of("membershipId", c), Map.of("membershipId", a), Map.of("membershipId", b))))
                .andExpect(status().isCreated());
        assertThat(created.andReturn().getResponse().getContentAsString()).doesNotContain("userId");
        JsonNode ack = data(created);
        assertThat(ack.path("resourceType").stringValue()).isEqualTo("GROUP_EXPENSE");
        assertThat(ack.path("revision").longValue()).isZero();
        assertThat(ack.path("receiptId").isNull()).isTrue();
        long first = ack.path("resourceId").longValue();

        JsonNode expense = data(mvc.perform(get(GROUPS + "/" + groupId + "/expenses/" + first)
                .header("Authorization", bob.bearer())).andExpect(status().isOk()));
        assertThat(expense.path("visibility").stringValue()).isEqualTo("FULL");
        assertThat(expense.path("status").stringValue()).isEqualTo("POSTED");
        assertThat(expense.path("authorMembershipId").longValue()).isEqualTo(a);
        assertThat(expense.path("author").path("username").stringValue()).isEqualTo("alice");
        assertThat(expense.path("amount").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(expense.path("splitMethod").stringValue()).isEqualTo("EQUAL");
        assertThat(decimals(expense.path("allocations"), "amount")).containsExactly("33.34", "33.33", "33.33");
        assertThat(ids(expense.path("allocations"), "membershipId")).containsExactly(a, b, c);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM group_financial_events WHERE expense_id = ?",
                Integer.class, first)).isEqualTo(2);

        // Bob pays 60: Alice owes 50 and Bob keeps 10. Within the Alice/Bob pair that nets against 33.33.
        create(bob, "e2", groupId, expense(revision, "60", "EXACT", List.of(
                Map.of("membershipId", a, "amount", new BigDecimal("50.00")),
                Map.of("membershipId", b, "amount", new BigDecimal("10")))))
                .andExpect(status().isCreated());

        JsonNode positions = data(mvc.perform(get(GROUPS + "/" + groupId + "/positions")
                .header("Authorization", carol.bearer())).andExpect(status().isOk()));
        assertThat(positions.path("totalElements").longValue()).isEqualTo(2);
        JsonNode ab = positions.path("items").get(0);
        assertThat(ids(ab.path("parties"), "membershipId")).containsExactly(a, b);
        assertThat(ab.path("kind").stringValue()).isEqualTo("SHARED_PAIR");
        assertThat(ab.path("revision").longValue()).isEqualTo(2);
        assertThat(ab.path("debtor").path("membershipId").longValue()).isEqualTo(a);
        assertThat(ab.path("creditor").path("membershipId").longValue()).isEqualTo(b);
        assertThat(ab.path("amount").decimalValue()).isEqualByComparingTo("16.67");
        JsonNode ac = positions.path("items").get(1);
        assertThat(ac.path("debtor").path("membershipId").longValue()).isEqualTo(c);
        assertThat(ac.path("amount").decimalValue()).isEqualByComparingTo("33.33");

        JsonNode mine = data(mvc.perform(get(GROUPS + "/" + groupId + "/positions").param("membershipId", String.valueOf(c))
                .header("Authorization", alice.bearer())).andExpect(status().isOk()));
        assertThat(mine.path("totalElements").longValue()).isEqualTo(1);

        JsonNode balances = data(mvc.perform(get(GROUPS + "/" + groupId + "/balances")
                .header("Authorization", carol.bearer())).andExpect(status().isOk()));
        assertThat(balances.path("visibility").stringValue()).isEqualTo("FULL");
        assertThat(balances.path("currency").stringValue()).isEqualTo("INR");
        assertThat(balances.path("totalExpense").decimalValue()).isEqualByComparingTo("160.00");
        assertThat(balances.path("expenseCount").longValue()).isEqualTo(2);
        JsonNode rows = balances.path("members").path("items");
        assertThat(ids(rows, "membershipId")).containsExactly(a, b, c);
        assertThat(decimals(rows, "lifetimePaid")).containsExactly("100.00", "60.00", "0.00");
        assertThat(decimals(rows, "lifetimeShare")).containsExactly("83.34", "43.33", "33.33");
        assertThat(decimals(rows, "netOutstanding")).containsExactly("16.66", "16.67", "-33.33");
        BigDecimal sum = BigDecimal.ZERO;
        for (JsonNode row : rows) sum = sum.add(row.path("netOutstanding").decimalValue());
        assertThat(sum).isEqualByComparingTo("0");

        reset(positionRepository, eventRepository);
        for (int page = 0; page < 3; page++) {
            JsonNode positionPage = data(mvc.perform(get(GROUPS + "/" + groupId + "/positions")
                    .header("Authorization", carol.bearer()).param("size", "1").param("page", String.valueOf(page))
                    .param("outstandingOnly", "true")).andExpect(status().isOk()));
            assertThat(positionPage.path("totalElements").longValue()).isEqualTo(2);
            assertThat(positionPage.path("items").size()).isEqualTo(page < 2 ? 1 : 0);
            if (page < 2) assertThat(positionPage.path("items").get(0).path("positionId").longValue())
                    .isEqualTo(positions.path("items").get(page).path("positionId").longValue());
            JsonNode memberPage = data(mvc.perform(get(GROUPS + "/" + groupId + "/balances")
                    .header("Authorization", carol.bearer()).param("size", "1").param("page", String.valueOf(page)))
                    .andExpect(status().isOk()));
            assertThat(memberPage.path("members").path("totalElements").longValue()).isEqualTo(3);
            assertThat(memberPage.path("members").path("items").get(0).path("membershipId").longValue())
                    .isEqualTo(rows.get(page).path("membershipId").longValue());
            assertThat(memberPage.path("members").path("items").get(0).path("netOutstanding").decimalValue())
                    .isEqualByComparingTo(rows.get(page).path("netOutstanding").decimalValue());
        }
        mvc.perform(get(GROUPS + "/" + groupId + "/balances").header("Authorization", carol.bearer())
                .param("size", "1").param("page", "3")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.members.items.length()").value(0))
                .andExpect(jsonPath("$.data.members.totalElements").value(3));
        verify(positionRepository, never()).findForGroup(anyLong(), any());
        verify(eventRepository, never()).sumsByPositionAndDebtor(anyLong());

        // Posting never changes the group revision or anyone's private ledger.
        assertThat(groupRevision(groupId)).isEqualTo(revision);
        assertThat(personalCounts()).isEqualTo(before);
    }

    @Test
    void payerMayBeOutsideParticipantsAndZeroSharesCreateNoDebt() throws Exception {
        long groupId = createGroup(alice, "Gift", "SHARED_EXPENSES");
        String code = createLink(alice, groupId);
        long a = myMembership(alice, groupId);
        long b = join(bob, code);
        long c = join(carol, code);
        long revision = groupRevision(groupId);

        long id = data(create(alice, "p1", groupId, expense(revision, "50.00", "PERCENT", List.of(
                Map.of("membershipId", b, "percentage", 0),
                Map.of("membershipId", c, "percentage", new BigDecimal("100.0000")))))
                .andExpect(status().isCreated())).path("resourceId").longValue();
        JsonNode expense = data(mvc.perform(get(GROUPS + "/" + groupId + "/expenses/" + id)
                .header("Authorization", alice.bearer())));
        assertThat(ids(expense.path("allocations"), "membershipId")).containsExactly(b, c);
        assertThat(decimals(expense.path("allocations"), "amount")).containsExactly("0.00", "50.00");
        assertThat(decimals(expense.path("allocations"), "percentage")).containsExactly("0.0000", "100.0000");
        assertThat(jdbc.queryForList("SELECT debtor_membership_id FROM group_financial_events WHERE expense_id = ?",
                Long.class, id)).containsExactly(c);

        // A share for the payer is their own spending, never a debt to themselves.
        create(alice, "p2", groupId, expense(revision, "10.00", "EXACT", List.of(
                Map.of("membershipId", a, "amount", new BigDecimal("10.00"))))).andExpect(status().isCreated());
        assertThat(count("group_financial_events")).isEqualTo(1);
        JsonNode balances = data(mvc.perform(get(GROUPS + "/" + groupId + "/balances")
                .header("Authorization", alice.bearer())));
        assertThat(decimals(balances.path("members").path("items"), "netOutstanding"))
                .containsExactly("50.00", "0.00", "-50.00");
        assertThat(decimals(balances.path("members").path("items"), "lifetimeShare"))
                .containsExactly("10.00", "0.00", "50.00");
    }

    @Test
    void reportsUseEffectiveRevisionsAndFormerMembersOnlySeeTheirOwnSlice() throws Exception {
        long groupId = createGroup(alice, "Report trip", "SHARED_EXPENSES");
        String code = createLink(alice, groupId);
        long aliceMembership = myMembership(alice, groupId);
        long bobMembership = join(bob, code);
        long oldCategory = category(alice, groupId, "Old category");
        long newCategory = category(alice, groupId, "Updated category");

        Map<String, Object> initial = expense(groupRevision(groupId), new BigDecimal("100.00"), "EXACT", List.of(
                Map.of("membershipId", aliceMembership, "amount", new BigDecimal("60.00")),
                Map.of("membershipId", bobMembership, "amount", new BigDecimal("40.00"))));
        initial.put("transactionDate", "2026-03-10");
        initial.put("groupCategoryId", oldCategory);
        initial.put("description", "Original bill");
        long expenseId = data(create(alice, "report-expense", groupId, initial).andExpect(status().isCreated()))
                .path("resourceId").longValue();

        Map<String, Object> replacement = expense(groupRevision(groupId), new BigDecimal("120.00"), "EXACT", List.of(
                Map.of("membershipId", aliceMembership, "amount", new BigDecimal("70.00")),
                Map.of("membershipId", bobMembership, "amount", new BigDecimal("50.00"))));
        replacement.remove("expectedGroupRevision");
        replacement.put("transactionDate", "2026-04-15");
        replacement.put("groupCategoryId", newCategory);
        replacement.put("description", "Corrected group bill");
        Map<String, Object> correction = Map.of("expectedGroupRevision", groupRevision(groupId),
                "expectedRevision", 0, "reason", "Corrected invoice", "replacement", replacement);
        send(post(GROUPS + "/" + groupId + "/expenses/" + expenseId + "/corrections"), alice,
                "report-correction", correction).andExpect(status().isOk());

        String report = GROUPS + "/" + groupId + "/reports";
        JsonNode summary = data(mvc.perform(get(report + "/summary")
                .param("fromDate", "2026-04-01").param("toDate", "2026-04-30")
                .param("memberMembershipId", String.valueOf(bobMembership))
                .header("Authorization", alice.bearer())).andExpect(status().isOk()));
        assertThat(summary.path("visibility").stringValue()).isEqualTo("FULL");
        assertThat(summary.path("totalExpense").decimalValue()).isEqualByComparingTo("120.00");
        assertThat(summary.path("expenseCount").longValue()).isEqualTo(1);
        assertThat(summary.path("totalPaid").decimalValue()).isEqualByComparingTo("120.00");
        assertThat(summary.path("totalAllocatedShare").decimalValue()).isEqualByComparingTo("120.00");
        assertThat(summary.path("expenseDateBasis").stringValue()).contains("effective expense revision");
        assertThat(summary.path("correctionDateBasis").stringValue()).contains("not a second expense");
        JsonNode bobTotals = summary.path("members").get(1);
        assertThat(bobTotals.path("membershipId").longValue()).isEqualTo(bobMembership);
        assertThat(bobTotals.path("allocatedShare").decimalValue()).isEqualByComparingTo("50.00");

        JsonNode categories = data(mvc.perform(get(report + "/categories")
                .param("fromDate", "2026-04-01").param("toDate", "2026-04-30")
                .header("Authorization", alice.bearer())).andExpect(status().isOk()));
        assertThat(categories.path("totalExpense").decimalValue()).isEqualByComparingTo("120.00");
        assertThat(categories.path("categories").get(0).path("groupCategoryId").longValue()).isEqualTo(newCategory);
        assertThat(categories.path("categories").get(0).path("categoryName").stringValue()).isEqualTo("Updated category");

        JsonNode activity = data(mvc.perform(get(GROUPS + "/" + groupId + "/expenses")
                .param("fromDate", "2026-04-01").param("toDate", "2026-04-30")
                .param("memberMembershipId", String.valueOf(bobMembership)).param("searchTerm", "Corrected")
                .header("Authorization", alice.bearer())).andExpect(status().isOk()));
        assertThat(activity.path("items").size()).isEqualTo(1);
        assertThat(activity.path("items").get(0).path("amount").decimalValue()).isEqualByComparingTo("120.00");

        send(post(GROUPS + "/" + groupId + "/leave"), bob, null, Map.of(
                "expectedGroupRevision", groupRevision(groupId), "expectedMemberRevision", 0)).andExpect(status().isOk());
        JsonNode formerSummary = data(mvc.perform(get(report + "/summary")
                .param("fromDate", "2026-04-01").param("toDate", "2026-04-30")
                .header("Authorization", bob.bearer())).andExpect(status().isOk()));
        assertThat(formerSummary.path("visibility").stringValue()).isEqualTo("PERSONAL_SLICE");
        assertThat(formerSummary.path("totalExpense").isNull()).isTrue();
        assertThat(formerSummary.path("expenseCount").isNull()).isTrue();
        assertThat(formerSummary.path("members").size()).isEqualTo(1);
        assertThat(formerSummary.path("members").get(0).path("membershipId").longValue()).isEqualTo(bobMembership);
        assertThat(formerSummary.path("members").get(0).path("allocatedShare").decimalValue()).isEqualByComparingTo("50.00");
        JsonNode formerCategories = data(mvc.perform(get(report + "/categories")
                .param("fromDate", "2026-04-01").param("toDate", "2026-04-30")
                .header("Authorization", bob.bearer())).andExpect(status().isOk()));
        assertThat(formerCategories.path("totalExpense").isNull()).isTrue();
        assertThat(formerCategories.path("categories").get(0).path("totalExpense").decimalValue())
                .isEqualByComparingTo("50.00");

        JsonNode dashboardActivity = data(mvc.perform(get("/api/v1/dashboard/group-activity")
                .header("Authorization", bob.bearer())).andExpect(status().isOk()));
        assertThat(dashboardActivity.path("activity").path("items").get(0).path("visibility").stringValue())
                .isEqualTo("PERSONAL_SLICE");
        assertThat(dashboardActivity.path("activity").path("items").get(0).path("amount").isNull()).isTrue();
        assertThat(dashboardActivity.toString()).doesNotContain("userId", "mobileNumber", "accountName");
        mvc.perform(get(report + "/summary").param("fromDate", "2026-04-01").param("toDate", "2026-04-30")
                .header("Authorization", dave.bearer())).andExpect(status().isNotFound());
    }

    @Test
    void previewIsAuthoritativeAndWritesNothing() throws Exception {
        long groupId = createGroup(alice, "Dinner", "SHARED_EXPENSES");
        String code = createLink(alice, groupId);
        long a = myMembership(alice, groupId);
        long b = join(bob, code);
        long c = join(carol, code);
        long revision = groupRevision(groupId);
        int keyed = count("financial_write_requests");

        JsonNode preview = data(send(post(GROUPS + "/" + groupId + "/expenses/preview"), alice, null,
                expense(revision, "100", "EQUAL", List.of(Map.of("membershipId", b), Map.of("membershipId", a),
                        Map.of("membershipId", c)))).andExpect(status().isOk()));
        assertThat(preview.path("amount").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(preview.path("currency").stringValue()).isEqualTo("INR");
        assertThat(preview.path("groupRevision").longValue()).isEqualTo(revision);
        assertThat(preview.path("payer").path("membershipId").longValue()).isEqualTo(a);
        assertThat(preview.path("payerShare").decimalValue()).isEqualByComparingTo("33.34");
        assertThat(decimals(preview.path("allocations"), "amount")).containsExactly("33.34", "33.33", "33.33");
        assertThat(decimals(preview.path("allocations"), "baseAmount")).containsExactly("33.33", "33.33", "33.33");
        assertThat(preview.path("allocations").get(0).path("remainderAwarded").booleanValue()).isTrue();
        assertThat(preview.path("rounding").path("remainderPaise").intValue()).isEqualTo(1);
        assertThat(preview.path("rounding").path("rule").stringValue()).isEqualTo("LARGEST_REMAINDER_LOWEST_MEMBERSHIP_ID");
        assertThat(preview.path("rounding").path("explanation").stringValue()).isNotBlank();
        assertThat(preview.path("obligations").size()).isEqualTo(2);
        assertThat(preview.path("obligations").get(0).path("creditor").path("membershipId").longValue()).isEqualTo(a);

        send(post(GROUPS + "/" + groupId + "/expenses/preview"), alice, null,
                expense(revision + 1, "100", "EQUAL", List.of(Map.of("membershipId", a))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("REVISION_CONFLICT"));
        send(post(GROUPS + "/" + groupId + "/expenses/preview"), dave, null,
                expense(revision, "100", "EQUAL", List.of(Map.of("membershipId", a))))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("GROUP_NOT_FOUND"));
        assertThat(count("group_expenses")).isZero();
        assertThat(count("group_positions")).isZero();
        assertThat(count("financial_write_requests")).isEqualTo(keyed);
    }

    // ---------------------------------------------------------------- validation

    @Test
    void rejectsInvalidAmountsSplitsAndFieldsWithoutWriting() throws Exception {
        long groupId = createGroup(alice, "Rules", "SHARED_EXPENSES");
        long a = myMembership(alice, groupId);
        long b = join(bob, createLink(alice, groupId));
        long revision = groupRevision(groupId);
        List<Map<String, Object>> both = List.of(Map.of("membershipId", a), Map.of("membershipId", b));
        String url = GROUPS + "/" + groupId + "/expenses";

        for (Object bad : List.of(0, -1, new BigDecimal("0.001"), new BigDecimal("100000000000000000"),
                new BigDecimal("0.00")))
            create(alice, "bad-" + UUID.randomUUID(), groupId, expense(revision, bad, "EQUAL", both))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_AMOUNT"));
        create(alice, "str", groupId, expense(revision, "100.00", "EQUAL", both)).andExpect(status().isCreated());
        raw(alice, "str-amount", url, "{\"expectedGroupRevision\":" + revision + ",\"amount\":\"100\","
                + "\"transactionDate\":\"2026-01-10\",\"description\":\"x\",\"split\":{\"method\":\"EQUAL\","
                + "\"participants\":[{\"membershipId\":" + a + "}]}}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors.amount").exists());
        raw(alice, "malformed", url, "{\"amount\":").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("BAD_REQUEST"));

        create(alice, "pct-sum", groupId, expense(revision, "10", "PERCENT", List.of(
                Map.of("membershipId", a, "percentage", 50), Map.of("membershipId", b, "percentage", new BigDecimal("49.9999")))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_PERCENTAGE"));
        create(alice, "pct-scale", groupId, expense(revision, "10", "PERCENT", List.of(
                Map.of("membershipId", a, "percentage", new BigDecimal("50.00001")),
                Map.of("membershipId", b, "percentage", new BigDecimal("49.99999")))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_PERCENTAGE"));
        create(alice, "pct-neg", groupId, expense(revision, "10", "PERCENT", List.of(
                Map.of("membershipId", a, "percentage", 110), Map.of("membershipId", b, "percentage", -10))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_PERCENTAGE"));
        create(alice, "exact-sum", groupId, expense(revision, "10", "EXACT", List.of(
                Map.of("membershipId", a, "amount", 5), Map.of("membershipId", b, "amount", new BigDecimal("4.99")))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_SPLIT"));
        create(alice, "exact-neg", groupId, expense(revision, "10", "EXACT", List.of(
                Map.of("membershipId", a, "amount", 11), Map.of("membershipId", b, "amount", -1))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_AMOUNT"));
        create(alice, "exact-zero", groupId, expense(revision, "10", "EXACT", List.of(
                Map.of("membershipId", a, "amount", 0))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_SPLIT"));
        create(alice, "dupe", groupId, expense(revision, "10", "EQUAL", List.of(
                Map.of("membershipId", b), Map.of("membershipId", b))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_SPLIT"));
        create(alice, "mixed-fields", groupId, expense(revision, "10", "EXACT", List.of(
                Map.of("membershipId", a, "percentage", 100))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
        create(alice, "method", groupId, expense(revision, "10", "SHARES", both))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
        create(alice, "empty", groupId, expense(revision, "10", "EQUAL", List.of()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));

        Map<String, Object> body = expense(revision, "10", "EQUAL", both);
        body.put("payerMembershipId", b);
        create(alice, "payer", groupId, body).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors.payerMembershipId").exists());
        body = expense(revision, "10", "EQUAL", both);
        body.put("ownerUserId", alice.user().getId());
        create(alice, "unknown", groupId, body).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.ownerUserId").exists());
        body = expense(revision, "10", "EQUAL", both);
        body.put("myPersonalPosting", Map.of("accountId", 1));
        create(alice, "personal", groupId, body).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("FEATURE_DISABLED"));
        body = expense(revision, "10", "EQUAL", both);
        body.put("transactionDate", "2026-02-30");
        body.put("description", "   ");
        create(alice, "date", groupId, body).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.transactionDate").exists())
                .andExpect(jsonPath("$.errors.description").exists());
        body = expense(revision, "10", "EQUAL", both);
        body.remove("split");
        create(alice, "nosplit", groupId, body).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.split").exists());
        create(alice, null, groupId, expense(revision, "10", "EQUAL", both)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("BAD_REQUEST"));

        assertThat(count("group_expenses")).isEqualTo(1);
        assertThat(count("group_expense_revisions")).isEqualTo(1);
    }

    @Test
    void enforcesMembershipCategoryGroupTypeArchiveAndRevision() throws Exception {
        long groupId = createGroup(alice, "Flat", "SHARED_EXPENSES");
        String code = createLink(alice, groupId);
        long a = myMembership(alice, groupId);
        long b = join(bob, code);
        long c = join(carol, code);
        long other = createGroup(dave, "Other", "SHARED_EXPENSES");
        long foreignMember = myMembership(dave, other);
        long foreignCategory = category(dave, other, "Fuel");
        long food = category(alice, groupId, "Food");
        long old = category(alice, groupId, "Old");
        send(patch(GROUPS + "/" + groupId + "/categories/" + old), alice, null, Map.of(
                "expectedGroupRevision", groupRevision(groupId), "expectedRevision", 0, "status", "INACTIVE"))
                .andExpect(status().isOk());
        send(post(GROUPS + "/" + groupId + "/leave"), carol, null,
                Map.of("expectedGroupRevision", groupRevision(groupId), "expectedMemberRevision", 0))
                .andExpect(status().isOk());
        long revision = groupRevision(groupId);

        create(alice, "foreign", groupId, expense(revision, "10", "EQUAL", List.of(Map.of("membershipId", a),
                Map.of("membershipId", foreignMember)))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("GROUP_MEMBER_NOT_FOUND"));
        create(alice, "guess", groupId, expense(revision, "10", "EQUAL", List.of(Map.of("membershipId", 999999))))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("GROUP_MEMBER_NOT_FOUND"));
        create(alice, "inactive", groupId, expense(revision, "10", "EQUAL", List.of(Map.of("membershipId", b),
                Map.of("membershipId", c)))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("MEMBER_INACTIVE"));
        create(carol, "former", groupId, expense(revision, "10", "EQUAL", List.of(Map.of("membershipId", a))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.errorCode").value("GROUP_PERMISSION_DENIED"));
        create(dave, "outsider", groupId, expense(revision, "10", "EQUAL", List.of(Map.of("membershipId", a))))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("GROUP_NOT_FOUND"));

        Map<String, Object> body = expense(revision, "10", "EQUAL", List.of(Map.of("membershipId", b)));
        body.put("groupCategoryId", foreignCategory);
        create(alice, "foreign-cat", groupId, body).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("GROUP_CATEGORY_NOT_FOUND"));
        body.put("groupCategoryId", old);
        create(alice, "old-cat", groupId, body).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("CATEGORY_INACTIVE"));
        create(alice, "stale", groupId, expense(revision - 1, "10", "EQUAL", List.of(Map.of("membershipId", b))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("REVISION_CONFLICT"));
        assertThat(count("group_expenses")).isZero();

        body.put("groupCategoryId", food);
        long id = data(create(bob, "food", groupId, body).andExpect(status().isCreated())).path("resourceId").longValue();
        mvc.perform(get(GROUPS + "/" + groupId + "/expenses/" + id).header("Authorization", alice.bearer()))
                .andExpect(jsonPath("$.data.groupCategory.id").value(food))
                .andExpect(jsonPath("$.data.groupCategory.name").value("Food"));

        long business = createGroup(alice, "Office", "BUSINESS_EXPENSES");
        create(alice, "business", business, expense(groupRevision(business), "10", "EQUAL",
                List.of(Map.of("membershipId", myMembership(alice, business))))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors.split").exists());
        assertThat(count("group_expenses")).isEqualTo(1);

        send(post(GROUPS + "/" + groupId + "/archive"), alice, null, Map.of("expectedRevision", revision))
                .andExpect(status().isOk());
        create(alice, "archived", groupId, expense(groupRevision(groupId), "10", "EQUAL", List.of(Map.of("membershipId", b))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("GROUP_ARCHIVED"));
        mvc.perform(get(GROUPS + "/" + groupId + "/expenses").header("Authorization", bob.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1));
        mvc.perform(get(GROUPS + "/" + groupId + "/balances").header("Authorization", bob.bearer()))
                .andExpect(status().isOk());
    }

    // ---------------------------------------------------------------- idempotency and races

    @Test
    void sameKeyReplaysAndChangedPayloadConflicts() throws Exception {
        long groupId = createGroup(alice, "Keys", "SHARED_EXPENSES");
        long a = myMembership(alice, groupId);
        long b = join(bob, createLink(alice, groupId));
        long revision = groupRevision(groupId);
        Map<String, Object> body = expense(revision, "30.00", "EQUAL", List.of(Map.of("membershipId", a),
                Map.of("membershipId", b)));

        long id = data(create(alice, "same", groupId, body).andExpect(status().isCreated())).path("resourceId").longValue();
        // Equivalent payload: participant order and amount formatting do not change the fingerprint.
        create(alice, "same", groupId, expense(revision, new BigDecimal("30"), "EQUAL", List.of(
                Map.of("membershipId", b), Map.of("membershipId", a)))).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.resourceId").value(id));
        create(alice, "same", groupId, expense(revision, "31.00", "EQUAL", List.of(Map.of("membershipId", a),
                Map.of("membershipId", b)))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_PAYLOAD_MISMATCH"));
        // A retry after the group revision moved still replays: replay precedes the stale-revision check.
        category(alice, groupId, "Later");
        assertThat(groupRevision(groupId)).isGreaterThan(revision);
        create(alice, "same", groupId, body).andExpect(status().isCreated()).andExpect(jsonPath("$.data.resourceId").value(id));
        // The key belongs to Alice; Bob may use the same text independently.
        create(bob, "same", groupId, body).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("REVISION_CONFLICT"));
        assertThat(count("group_expenses")).isEqualTo(1);
        assertThat(count("group_financial_events")).isEqualTo(1);
    }

    @Test
    void concurrentSameKeyCreatesOnceAndConcurrentPostsKeepPositionsConsistent() throws Exception {
        long groupId = createGroup(alice, "Race", "SHARED_EXPENSES");
        String code = createLink(alice, groupId);
        long a = myMembership(alice, groupId);
        long b = join(bob, code);
        long c = join(carol, code);
        long revision = groupRevision(groupId);
        List<Map<String, Object>> all = List.of(Map.of("membershipId", a), Map.of("membershipId", b),
                Map.of("membershipId", c));

        List<Callable<Long>> same = new ArrayList<>();
        for (int i = 0; i < 4; i++) same.add(() -> data(create(alice, "race-same", groupId,
                expense(revision, "100", "EQUAL", all)).andExpect(status().isCreated())).path("resourceId").longValue());
        assertThat(race(same).stream().distinct()).hasSize(1);
        assertThat(count("group_expenses")).isEqualTo(1);

        List<Callable<Integer>> different = new ArrayList<>();
        Actor[] payers = {alice, bob, carol, alice, bob, carol};
        for (int i = 0; i < payers.length; i++) {
            Actor payer = payers[i];
            String key = "race-" + i;
            different.add(() -> create(payer, key, groupId, expense(revision, "10.00", "EQUAL", all))
                    .andReturn().getResponse().getStatus());
        }
        assertThat(race(different)).containsOnly(201);
        assertThat(count("group_expenses")).isEqualTo(7);
        assertThat(count("group_financial_events")).isEqualTo(14);
        assertThat(count("group_positions")).isEqualTo(3);
        // Every position revision equals its event count, with no gaps or duplicates.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM group_positions p WHERE p.revision <> "
                + "(SELECT COUNT(*) FROM group_financial_events e WHERE e.position_id = p.id)", Integer.class)).isZero();
        JsonNode rows = data(mvc.perform(get(GROUPS + "/" + groupId + "/balances").header("Authorization", bob.bearer())))
                .path("members").path("items");
        BigDecimal sum = BigDecimal.ZERO;
        for (JsonNode row : rows) sum = sum.add(row.path("netOutstanding").decimalValue());
        assertThat(sum).isEqualByComparingTo("0");
    }

    // ---------------------------------------------------------------- visibility

    @Test
    void formerMembersSeeOnlyTheirOwnSliceAndGuessedIdsAreNotFound() throws Exception {
        long groupId = createGroup(alice, "House", "SHARED_EXPENSES");
        String code = createLink(alice, groupId);
        long a = myMembership(alice, groupId);
        long b = join(bob, code);
        long c = join(carol, code);
        long revision = groupRevision(groupId);
        long shared = data(create(alice, "h1", groupId, expense(revision, "90", "EQUAL", List.of(
                Map.of("membershipId", a), Map.of("membershipId", b), Map.of("membershipId", c)))))
                .path("resourceId").longValue();
        long unrelated = data(create(carol, "h2", groupId, expense(revision, "30", "EXACT", List.of(
                Map.of("membershipId", a, "amount", 30))))).path("resourceId").longValue();
        long authored = data(create(bob, "h3", groupId, expense(revision, "20", "EQUAL", List.of(
                Map.of("membershipId", b), Map.of("membershipId", c))))).path("resourceId").longValue();
        long other = createGroup(dave, "Other", "SHARED_EXPENSES");
        long foreign = data(create(dave, "h4", other, expense(groupRevision(other), "5", "EQUAL", List.of(
                Map.of("membershipId", myMembership(dave, other)))))).path("resourceId").longValue();

        send(post(GROUPS + "/" + groupId + "/leave"), bob, null,
                Map.of("expectedGroupRevision", groupRevision(groupId), "expectedMemberRevision", 0))
                .andExpect(status().isOk());

        JsonNode list = data(mvc.perform(get(GROUPS + "/" + groupId + "/expenses").header("Authorization", bob.bearer()))
                .andExpect(status().isOk()));
        assertThat(list.path("totalElements").longValue()).isEqualTo(2);
        for (JsonNode item : list.path("items")) {
            if (item.path("id").longValue() == shared) {
                assertThat(item.path("visibility").stringValue()).isEqualTo("PERSONAL_SLICE");
                assertThat(item.path("amount").isNull()).isTrue();
                assertThat(item.path("participantCount").isNull()).isTrue();
                assertThat(item.path("myShare").decimalValue()).isEqualByComparingTo("30.00");
            } else {
                assertThat(item.path("id").longValue()).isEqualTo(authored);
                assertThat(item.path("visibility").stringValue()).isEqualTo("FULL");
                assertThat(item.path("amount").decimalValue()).isEqualByComparingTo("20.00");
            }
        }
        JsonNode slice = data(mvc.perform(get(GROUPS + "/" + groupId + "/expenses/" + shared)
                .header("Authorization", bob.bearer())).andExpect(status().isOk()));
        assertThat(slice.path("allocations").size()).isEqualTo(1);
        assertThat(slice.path("allocations").get(0).path("membershipId").longValue()).isEqualTo(b);
        assertThat(slice.path("allocations").get(0).path("percentage").isNull()).isTrue();
        assertThat(slice.path("splitMethod").isNull()).isTrue();
        mvc.perform(get(GROUPS + "/" + groupId + "/expenses/" + unrelated).header("Authorization", bob.bearer()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("GROUP_EXPENSE_NOT_FOUND"));
        mvc.perform(get(GROUPS + "/" + groupId + "/expenses/" + foreign).header("Authorization", alice.bearer()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("GROUP_EXPENSE_NOT_FOUND"));
        mvc.perform(get(GROUPS + "/" + other + "/expenses/" + foreign).header("Authorization", alice.bearer()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("GROUP_NOT_FOUND"));
        for (String path : List.of("/expenses", "/positions", "/balances"))
            mvc.perform(get(GROUPS + "/" + groupId + path).header("Authorization", dave.bearer()))
                    .andExpect(status().isNotFound());

        JsonNode positions = data(mvc.perform(get(GROUPS + "/" + groupId + "/positions")
                .header("Authorization", bob.bearer())).andExpect(status().isOk()));
        positions.path("items").forEach(p -> assertThat(ids(p.path("parties"), "membershipId")).contains(b));
        assertThat(positions.path("totalElements").longValue()).isEqualTo(2);
        mvc.perform(get(GROUPS + "/" + groupId + "/positions").param("membershipId", String.valueOf(c))
                .header("Authorization", bob.bearer())).andExpect(status().isForbidden());
        mvc.perform(get(GROUPS + "/" + groupId + "/positions").param("membershipId", String.valueOf(myMembership(dave, other)))
                .header("Authorization", alice.bearer())).andExpect(status().isNotFound());

        JsonNode balances = data(mvc.perform(get(GROUPS + "/" + groupId + "/balances")
                .header("Authorization", bob.bearer())).andExpect(status().isOk()));
        assertThat(balances.path("visibility").stringValue()).isEqualTo("PERSONAL_SLICE");
        assertThat(balances.path("totalExpense").isNull()).isTrue();
        JsonNode own = balances.path("members").path("items");
        assertThat(own.size()).isEqualTo(1);
        assertThat(own.get(0).path("membershipId").longValue()).isEqualTo(b);
        assertThat(own.get(0).path("status").stringValue()).isEqualTo("LEFT");
        // Bob owes Alice 30 and Carol owes Bob 10: his historical balance stays intact after leaving.
        assertThat(own.get(0).path("netOutstanding").decimalValue()).isEqualByComparingTo("-20.00");
    }

    @Test
    void listsAreFilteredAndPaginatedWithStableOrdering() throws Exception {
        long groupId = createGroup(alice, "Year", "SHARED_EXPENSES");
        long a = myMembership(alice, groupId);
        long b = join(bob, createLink(alice, groupId));
        long food = category(alice, groupId, "Food");
        long revision = groupRevision(groupId);
        long jan = postOn(alice, groupId, revision, "2026-01-05", null, List.of(Map.of("membershipId", a), Map.of("membershipId", b)));
        long febFood = postOn(alice, groupId, revision, "2026-02-05", food, List.of(Map.of("membershipId", b)));
        long febBob = postOn(bob, groupId, revision, "2026-02-05", null, List.of(Map.of("membershipId", a)));
        String url = GROUPS + "/" + groupId + "/expenses";

        assertThat(ids(page(get(url)).path("items"), "id")).containsExactly(febBob, febFood, jan);
        JsonNode first = page(get(url).param("size", "2"));
        assertThat(first.path("totalPages").intValue()).isEqualTo(2);
        assertThat(ids(first.path("items"), "id")).containsExactly(febBob, febFood);
        assertThat(ids(page(get(url).param("size", "2").param("page", "1")).path("items"), "id")).containsExactly(jan);
        assertThat(ids(page(get(url).param("fromDate", "2026-02-01")).path("items"), "id")).containsExactly(febBob, febFood);
        assertThat(ids(page(get(url).param("toDate", "2026-01-31")).path("items"), "id")).containsExactly(jan);
        assertThat(ids(page(get(url).param("groupCategoryId", String.valueOf(food))).path("items"), "id"))
                .containsExactly(febFood);
        assertThat(ids(page(get(url).param("authorMembershipId", String.valueOf(b))).path("items"), "id"))
                .containsExactly(febBob);
        assertThat(ids(page(get(url).param("searchTerm", "dinner").param("authorMembershipId", String.valueOf(a))
                .param("toDate", "2026-01-31")).path("items"), "id")).containsExactly(jan);
        assertThat(ids(page(get(url).param("participantMembershipId", String.valueOf(a))).path("items"), "id"))
                .containsExactly(febBob, jan);
        assertThat(page(get(url).param("status", "REVERSED")).path("totalElements").longValue()).isZero();
        assertThat(page(get(url).param("status", "POSTED")).path("totalElements").longValue()).isEqualTo(3);
        JsonNode item = page(get(url).param("authorMembershipId", String.valueOf(a)).param("toDate", "2026-01-31"))
                .path("items").get(0);
        assertThat(item.path("participantCount").intValue()).isEqualTo(2);
        assertThat(item.path("myShare").decimalValue()).isEqualByComparingTo("5.00");

        mvc.perform(get(url).param("status", "DRAFT").header("Authorization", alice.bearer()))
                .andExpect(status().isBadRequest());
        mvc.perform(get(url).param("fromDate", "2026-03-01").param("toDate", "2026-02-01")
                .header("Authorization", alice.bearer())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_DATE_RANGE"));
        mvc.perform(get(url).param("size", "101").header("Authorization", alice.bearer()))
                .andExpect(status().isBadRequest());
        mvc.perform(get(url)).andExpect(status().isUnauthorized());
    }

    // ---------------------------------------------------------------- helpers

    private long postOn(Actor payer, long groupId, long revision, String date, Long categoryId,
                      List<Map<String, Object>> participants) throws Exception {
        Map<String, Object> body = expense(revision, "10", "EQUAL", participants);
        body.put("transactionDate", date);
        if (categoryId != null) body.put("groupCategoryId", categoryId);
        return data(create(payer, "list-" + UUID.randomUUID(), groupId, body).andExpect(status().isCreated()))
                .path("resourceId").longValue();
    }

    private JsonNode page(MockHttpServletRequestBuilder request) throws Exception {
        return data(mvc.perform(request.header("Authorization", alice.bearer())).andExpect(status().isOk()));
    }

    static Map<String, Object> expense(long revision, Object amount, String method, List<Map<String, Object>> participants) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("expectedGroupRevision", revision);
        body.put("amount", amount instanceof String text ? new BigDecimal(text) : amount);
        body.put("transactionDate", "2026-01-10");
        body.put("description", "Dinner");
        body.put("split", Map.of("method", method, "participants", participants));
        return body;
    }

    private ResultActions create(Actor actor, String key, long groupId, Object body) throws Exception {
        return send(post(GROUPS + "/" + groupId + "/expenses"), actor, key, body);
    }

    private ResultActions raw(Actor actor, String key, String url, String json) throws Exception {
        return mvc.perform(post(url).header("Authorization", actor.bearer()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private Actor actor(String username) throws Exception {
        User user = GroupIdentityTestSupport.createUser(users, passwords, "+91987651%04d".formatted(phone++));
        Actor actor = new Actor(user, "Bearer " + jwt.createAccessToken(user.getId()));
        mvc.perform(post("/api/v1/users/me/group-identity").header("Authorization", actor.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of("username", username))))
                .andExpect(status().isCreated());
        return actor;
    }

    private ResultActions send(MockHttpServletRequestBuilder request, Actor actor, String key, Object body) throws Exception {
        request.header("Authorization", actor.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(body));
        if (key != null) request.header("Idempotency-Key", key);
        return mvc.perform(request);
    }

    private long createGroup(Actor owner, String name, String type) throws Exception {
        return data(send(post(GROUPS), owner, "create-" + UUID.randomUUID(),
                Map.of("name", name, "type", type, "currency", "INR")).andExpect(status().isCreated()))
                .path("id").longValue();
    }

    private long category(Actor manager, long groupId, String name) throws Exception {
        return data(send(post(GROUPS + "/" + groupId + "/categories"), manager, null,
                Map.of("expectedGroupRevision", groupRevision(groupId), "name", name)).andExpect(status().isCreated()))
                .path("category").path("id").longValue();
    }

    private String createLink(Actor manager, long groupId) throws Exception {
        return data(send(post(GROUPS + "/" + groupId + "/invite-links"), manager, null,
                Map.of("expectedGroupRevision", groupRevision(groupId), "clientRequestId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated())).path("code").stringValue();
    }

    private long join(Actor actor, String code) throws Exception {
        return data(send(post(LINKS + "/accept"), actor, null, Map.of("code", code)).andExpect(status().isOk()))
                .path("group").path("myMembership").path("id").longValue();
    }

    private long myMembership(Actor actor, long groupId) throws Exception {
        return data(mvc.perform(get(GROUPS + "/" + groupId).header("Authorization", actor.bearer())))
                .path("myMembership").path("id").longValue();
    }

    private long groupRevision(long groupId) {
        return jdbc.queryForObject("SELECT revision FROM expense_groups WHERE id = ?", Long.class, groupId);
    }

    private Map<String, Long> personalCounts() {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String table : PERSONAL_TABLES)
            counts.put(table, jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class));
        return counts;
    }

    /** Responses are read with exact decimals so amounts are compared without binary floating point. */
    private JsonNode data(ResultActions result) throws Exception {
        return mapper.readerFor(JsonNode.class).with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .<JsonNode>readValue(result.andReturn().getResponse().getContentAsString()).path("data");
    }

    private static List<String> decimals(JsonNode items, String field) {
        List<String> values = new ArrayList<>();
        items.forEach(item -> values.add(item.path(field).decimalValue().toPlainString()));
        return values;
    }

    private static List<Long> ids(JsonNode items, String field) {
        List<Long> values = new ArrayList<>();
        items.forEach(item -> values.add(item.path(field).longValue()));
        return values;
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }

    private static <T> List<T> race(List<Callable<T>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CyclicBarrier barrier = new CyclicBarrier(tasks.size());
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) futures.add(pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return task.call();
            }));
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) results.add(future.get(60, TimeUnit.SECONDS));
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
