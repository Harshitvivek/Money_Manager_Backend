package com.moneymanager.group;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moneymanager.security.JwtService;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {"app.groups.lookup-max-requests=200", "app.groups.invite-link-max-requests=200",
        "app.features.group-personal-projection=false"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GroupBusinessExpenseTests {
    static final String GROUPS = "/api/v1/groups";
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwords;
    @Autowired private JwtService jwt;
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
    void employeeSpendIsBusinessExpenseAndLiabilityWithNoDistributionToColleagues() throws Exception {
        long groupId = createGroup(alice, "Office", "BUSINESS_EXPENSES");
        String code = createLink(alice, groupId);
        long a = myMembership(alice, groupId);
        long b = join(bob, code);
        long c = join(carol, code);
        long revision = groupRevision(groupId);
        long entity = jdbc.queryForObject("SELECT id FROM group_business_entities WHERE group_id = ?", Long.class, groupId);
        Map<String, Long> before = personalCounts();

        ResultActions created = create(bob, "b1", groupId, claim(revision, "1000")).andExpect(status().isCreated());
        assertThat(created.andReturn().getResponse().getContentAsString()).doesNotContain("userId");
        JsonNode ack = data(created);
        assertThat(ack.path("resourceType").stringValue()).isEqualTo("GROUP_EXPENSE");
        long id = ack.path("resourceId").longValue();
        JsonNode workspace = data(mvc.perform(get(GROUPS + "/" + groupId + "/financial-activity")
                .header("Authorization", bob.bearer())).andExpect(status().isOk()));
        assertThat(workspace.path("items").size()).isEqualTo(1);
        assertThat(workspace.path("items").get(0).path("expenseKind").stringValue()).isEqualTo("BUSINESS");
        assertThat(workspace.path("items").get(0).path("amount").decimalValue()).isEqualByComparingTo("1000.00");
        assertThat(workspace.path("items").get(0).path("myShare").isNull()).isTrue();
        JsonNode ownBalance = data(mvc.perform(get(GROUPS + "/" + groupId + "/balances/mine")
                .header("Authorization", bob.bearer())).andExpect(status().isOk()));
        assertThat(ownBalance.path("netOutstanding").decimalValue()).isEqualByComparingTo("1000.00");
        JsonNode overview = data(mvc.perform(get(GROUPS + "/overview")
                .header("Authorization", bob.bearer())).andExpect(status().isOk()));
        assertThat(overview.path("items").get(0).path("netOutstanding").decimalValue()).isEqualByComparingTo("1000.00");
        assertThat(overview.path("items").get(0).path("latestActivity").path("kind").stringValue()).isEqualTo("CREATED");

        JsonNode expense = data(mvc.perform(get(GROUPS + "/" + groupId + "/expenses/" + id)
                .header("Authorization", carol.bearer())).andExpect(status().isOk()));
        assertThat(expense.path("expenseKind").stringValue()).isEqualTo("BUSINESS");
        assertThat(expense.path("visibility").stringValue()).isEqualTo("FULL");
        assertThat(expense.path("authorMembershipId").longValue()).isEqualTo(b);
        assertThat(expense.path("amount").decimalValue()).isEqualByComparingTo("1000.00");
        assertThat(expense.path("splitMethod").isNull()).isTrue();
        assertThat(expense.path("allocations").size()).isZero();
        JsonNode claim = expense.path("businessClaim");
        assertThat(claim.path("business").path("kind").stringValue()).isEqualTo("BUSINESS");
        assertThat(claim.path("business").path("groupId").longValue()).isEqualTo(groupId);
        assertThat(claim.path("business").path("businessEntityId").longValue()).isEqualTo(entity);
        assertThat(claim.path("business").path("name").stringValue()).isEqualTo("Office");
        assertThat(claim.path("business").path("membershipId").isNull()).isTrue();
        assertThat(claim.path("claimantMembershipId").longValue()).isEqualTo(b);
        assertThat(claim.path("claimant").path("username").stringValue()).isEqualTo("bob");
        assertThat(claim.path("amount").decimalValue()).isEqualByComparingTo("1000.00");

        // One auditable obligation: the business owes the claimant; nothing is allocated to colleagues.
        assertThat(count("group_expense_allocations")).isZero();
        Map<String, Object> event = jdbc.queryForMap("SELECT event_type, debtor_membership_id, creditor_membership_id,"
                + " business_entity_id, amount FROM group_financial_events WHERE expense_id = ?", id);
        assertThat(event.get("event_type")).isEqualTo("BUSINESS_CLAIM");
        assertThat(event.get("debtor_membership_id")).isNull();
        assertThat(((Number) event.get("creditor_membership_id")).longValue()).isEqualTo(b);
        assertThat(((Number) event.get("business_entity_id")).longValue()).isEqualTo(entity);
        assertThat((BigDecimal) event.get("amount")).isEqualByComparingTo("1000.00");
        assertThat(jdbc.queryForMap("SELECT expense_kind, claimant_membership_id, business_entity_id, split_method"
                + " FROM group_expense_revisions WHERE expense_id = ?", id))
                .containsEntry("expense_kind", "BUSINESS").containsEntry("split_method", null);

        JsonNode positions = data(mvc.perform(get(GROUPS + "/" + groupId + "/positions")
                .header("Authorization", alice.bearer())).andExpect(status().isOk()));
        assertThat(positions.path("totalElements").longValue()).isEqualTo(1);
        JsonNode position = positions.path("items").get(0);
        assertThat(position.path("kind").stringValue()).isEqualTo("BUSINESS_CLAIM");
        assertThat(position.path("parties").get(0).path("kind").stringValue()).isEqualTo("BUSINESS");
        assertThat(position.path("parties").get(1).path("membershipId").longValue()).isEqualTo(b);
        assertThat(position.path("debtor").path("kind").stringValue()).isEqualTo("BUSINESS");
        assertThat(position.path("creditor").path("membershipId").longValue()).isEqualTo(b);
        assertThat(position.path("amount").decimalValue()).isEqualByComparingTo("1000.00");

        JsonNode balances = data(mvc.perform(get(GROUPS + "/" + groupId + "/balances")
                .header("Authorization", carol.bearer())).andExpect(status().isOk()));
        assertThat(balances.path("groupType").stringValue()).isEqualTo("BUSINESS_EXPENSES");
        assertThat(balances.path("totalExpense").decimalValue()).isEqualByComparingTo("1000.00");
        JsonNode rows = balances.path("members").path("items");
        assertThat(ids(rows, "membershipId")).containsExactly(a, b, c);
        assertThat(decimals(rows, "lifetimePaid")).containsExactly("0.00", "1000.00", "0.00");
        assertThat(decimals(rows, "netOutstanding")).containsExactly("0.00", "1000.00", "0.00");
        rows.forEach(row -> assertThat(row.path("lifetimeShare").isNull()).isTrue());
        JsonNode business = balances.path("business");
        assertThat(business.path("business").path("businessEntityId").longValue()).isEqualTo(entity);
        assertThat(business.path("totalLiability").decimalValue()).isEqualByComparingTo("1000.00");
        assertThat(business.path("totalReceivable").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(business.path("netOutstanding").decimalValue()).isEqualByComparingTo("-1000.00");
        assertThat(business.path("offsetsMemberBalances").booleanValue()).isTrue();
        assertThat(ledgerSum(balances)).isEqualByComparingTo("0");

        // The owner may claim too; the claimant may be named explicitly when it is themselves.
        Map<String, Object> owner = claim(revision, "250.50");
        owner.put("claimantMembershipId", a);
        create(alice, "a1", groupId, owner).andExpect(status().isCreated());
        balances = data(mvc.perform(get(GROUPS + "/" + groupId + "/balances").header("Authorization", bob.bearer())));
        assertThat(balances.path("business").path("totalLiability").decimalValue()).isEqualByComparingTo("1250.50");
        assertThat(decimals(balances.path("members").path("items"), "netOutstanding"))
                .containsExactly("250.50", "1000.00", "0.00");
        assertThat(ledgerSum(balances)).isEqualByComparingTo("0");
        create(bob, "b2", groupId, claim(revision, "0.01")).andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("SELECT revision FROM group_positions WHERE employee_membership_id = ?",
                Long.class, b)).isEqualTo(2);
        assertThat(count("group_positions")).isEqualTo(2);

        JsonNode list = data(mvc.perform(get(GROUPS + "/" + groupId + "/expenses").header("Authorization", carol.bearer())));
        assertThat(list.path("totalElements").longValue()).isEqualTo(3);
        list.path("items").forEach(item -> {
            assertThat(item.path("expenseKind").stringValue()).isEqualTo("BUSINESS");
            assertThat(item.path("participantCount").isNull()).isTrue();
            assertThat(item.path("myShare").isNull()).isTrue();
            assertThat(item.path("businessClaim").path("amount").decimalValue())
                    .isEqualByComparingTo(item.path("amount").decimalValue());
        });

        // Neither the group revision nor any private ledger changes.
        assertThat(groupRevision(groupId)).isEqualTo(revision);
        assertThat(personalCounts()).isEqualTo(before);
    }

    @Test
    void previewIsAuthoritativeAndWritesNothing() throws Exception {
        long groupId = createGroup(alice, "Office", "BUSINESS_EXPENSES");
        long b = join(bob, createLink(alice, groupId));
        int keyed = count("financial_write_requests");
        JsonNode preview = data(send(post(GROUPS + "/" + groupId + "/expenses/preview"), bob, null,
                claim(groupRevision(groupId), "1000.5")).andExpect(status().isOk()));
        assertThat(preview.path("expenseKind").stringValue()).isEqualTo("BUSINESS");
        assertThat(preview.path("amount").decimalValue()).isEqualByComparingTo("1000.50");
        assertThat(preview.path("splitMethod").isNull()).isTrue();
        assertThat(preview.path("payerShare").isNull()).isTrue();
        assertThat(preview.path("rounding").isNull()).isTrue();
        assertThat(preview.path("allocations").size()).isZero();
        assertThat(preview.path("obligations").size()).isZero();
        assertThat(preview.path("payer").path("membershipId").longValue()).isEqualTo(b);
        assertThat(preview.path("businessClaim").path("claimantMembershipId").longValue()).isEqualTo(b);
        assertThat(preview.path("businessClaim").path("business").path("kind").stringValue()).isEqualTo("BUSINESS");
        assertThat(preview.path("businessClaim").path("amount").decimalValue()).isEqualByComparingTo("1000.50");
        assertThat(count("group_expenses")).isZero();
        assertThat(count("group_positions")).isZero();
        assertThat(count("financial_write_requests")).isEqualTo(keyed);
    }

    // ---------------------------------------------------------------- validation and boundaries

    @Test
    void rejectsSplitFieldsOnBusinessAndBusinessFieldsOnSharedAndOtherClaimants() throws Exception {
        long groupId = createGroup(alice, "Office", "BUSINESS_EXPENSES");
        String code = createLink(alice, groupId);
        long a = myMembership(alice, groupId);
        long b = join(bob, code);
        long c = join(carol, code);
        long revision = groupRevision(groupId);
        long shared = createGroup(alice, "Trip", "SHARED_EXPENSES");
        long sharedA = myMembership(alice, shared);

        Map<String, Object> body = claim(revision, "10");
        body.put("split", Map.of("method", "EQUAL", "participants", List.of(Map.of("membershipId", b))));
        create(bob, "split", groupId, body).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors.split").exists());
        body.put("claimantMembershipId", b);
        create(bob, "split-claimant", groupId, body).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.claimantMembershipId").exists());

        for (long other : List.of(a, c))
            create(bob, "other-" + other, groupId, with(claim(revision, "10"), "claimantMembershipId", other))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.errorCode").value("GROUP_PERMISSION_DENIED"));
        send(post(GROUPS + "/" + groupId + "/expenses/preview"), alice, null,
                with(claim(revision, "10"), "claimantMembershipId", b))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.errorCode").value("GROUP_PERMISSION_DENIED"));
        create(bob, "payer", groupId, with(claim(revision, "10"), "payerMembershipId", a))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.payerMembershipId").exists());
        create(bob, "personal", groupId, with(claim(revision, "10"), "myPersonalPosting", Map.of("accountId", 1)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("FEATURE_DISABLED"));
        create(bob, "unknown", groupId, with(claim(revision, "10"), "businessEntityId", 1))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.businessEntityId").exists());
        create(bob, "guess", groupId, with(claim(revision, "10"), "claimantMembershipId", "x"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.claimantMembershipId").exists());
        for (Object bad : List.of(0, -1, new BigDecimal("0.001"), new BigDecimal("100000000000000000")))
            create(bob, "bad-" + UUID.randomUUID(), groupId, claim(revision, bad))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_AMOUNT"));
        create(bob, "stale", groupId, claim(revision + 1, "10"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("REVISION_CONFLICT"));
        create(dave, "outsider", groupId, claim(revision, "10"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("GROUP_NOT_FOUND"));

        // Business-only shapes are refused on a shared group.
        long sharedRevision = groupRevision(shared);
        create(alice, "shared-nosplit", shared, claim(sharedRevision, "10")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.split").exists());
        create(alice, "shared-claimant", shared, with(claim(sharedRevision, "10"), "claimantMembershipId", sharedA))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.claimantMembershipId").exists());

        assertThat(count("group_expenses")).isZero();
        assertThat(count("group_financial_events")).isZero();
        assertThat(count("group_positions")).isZero();

        // Exact amounts are kept to the paisa.
        long id = data(create(bob, "exact", groupId, claim(revision, "1234.5")).andExpect(status().isCreated()))
                .path("resourceId").longValue();
        assertThat(jdbc.queryForObject("SELECT amount FROM group_financial_events WHERE expense_id = ?",
                BigDecimal.class, id)).isEqualByComparingTo("1234.50");
    }

    @Test
    void exactRetryReplaysChangedPayloadConflictsAndConcurrentClaimsSerialize() throws Exception {
        long groupId = createGroup(alice, "Office", "BUSINESS_EXPENSES");
        String code = createLink(alice, groupId);
        long b = join(bob, code);
        long c = join(carol, code);
        long revision = groupRevision(groupId);

        String first = create(bob, "same", groupId, claim(revision, "500")).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String again = create(bob, "same", groupId, claim(revision, "500.00")).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        assertThat(again).isEqualTo(first);
        create(bob, "same", groupId, claim(revision, "501")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_PAYLOAD_MISMATCH"));
        create(bob, "same", groupId, with(claim(revision, "500"), "claimantMembershipId", b))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_PAYLOAD_MISMATCH"));
        assertThat(count("group_expenses")).isEqualTo(1);

        // Two first claims for Carol plus parallel claims for Bob, including one duplicate key.
        List<Integer> statuses = race(List.of(
                () -> create(carol, "c-1", groupId, claim(revision, "100")).andReturn().getResponse().getStatus(),
                () -> create(carol, "c-2", groupId, claim(revision, "200")).andReturn().getResponse().getStatus(),
                () -> create(bob, "b-1", groupId, claim(revision, "10")).andReturn().getResponse().getStatus(),
                () -> create(bob, "b-1", groupId, claim(revision, "10")).andReturn().getResponse().getStatus()));
        assertThat(statuses).containsOnly(201);
        assertThat(count("group_expenses")).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM group_positions WHERE employee_membership_id = ?",
                Integer.class, c)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT revision FROM group_positions WHERE employee_membership_id = ?",
                Long.class, c)).isEqualTo(2);
        JsonNode balances = data(mvc.perform(get(GROUPS + "/" + groupId + "/balances").header("Authorization", alice.bearer())));
        assertThat(balances.path("business").path("totalLiability").decimalValue()).isEqualByComparingTo("810.00");
        assertThat(ledgerSum(balances)).isEqualByComparingTo("0");
    }

    // ---------------------------------------------------------------- lifecycle and visibility

    @Test
    void removedEmployeeKeepsOwnClaimWithoutSeeingUnrelatedActivity() throws Exception {
        long groupId = createGroup(alice, "Office", "BUSINESS_EXPENSES");
        String code = createLink(alice, groupId);
        long b = join(bob, code);
        long c = join(carol, code);
        long revision = groupRevision(groupId);
        long bobs = data(create(bob, "b", groupId, claim(revision, "1000"))).path("resourceId").longValue();
        long carols = data(create(carol, "c", groupId, claim(revision, "200"))).path("resourceId").longValue();
        send(post(GROUPS + "/" + groupId + "/members/" + b + "/remove"), alice, null, Map.of(
                "expectedGroupRevision", groupRevision(groupId), "expectedMemberRevision", memberRevision(b)))
                .andExpect(status().isOk());

        JsonNode list = data(mvc.perform(get(GROUPS + "/" + groupId + "/expenses").header("Authorization", bob.bearer()))
                .andExpect(status().isOk()));
        assertThat(ids(list.path("items"), "id")).containsExactly(bobs);
        mvc.perform(get(GROUPS + "/" + groupId + "/expenses/" + bobs).header("Authorization", bob.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.businessClaim.claimantMembershipId").value(b));
        mvc.perform(get(GROUPS + "/" + groupId + "/expenses/" + carols).header("Authorization", bob.bearer()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("GROUP_EXPENSE_NOT_FOUND"));

        JsonNode positions = data(mvc.perform(get(GROUPS + "/" + groupId + "/positions")
                .header("Authorization", bob.bearer())).andExpect(status().isOk()));
        assertThat(positions.path("totalElements").longValue()).isEqualTo(1);
        assertThat(positions.path("items").get(0).path("creditor").path("membershipId").longValue()).isEqualTo(b);
        assertThat(positions.path("items").get(0).path("amount").decimalValue()).isEqualByComparingTo("1000.00");
        mvc.perform(get(GROUPS + "/" + groupId + "/positions").param("membershipId", String.valueOf(c))
                .header("Authorization", bob.bearer())).andExpect(status().isForbidden());

        JsonNode balances = data(mvc.perform(get(GROUPS + "/" + groupId + "/balances")
                .header("Authorization", bob.bearer())).andExpect(status().isOk()));
        assertThat(balances.path("visibility").stringValue()).isEqualTo("PERSONAL_SLICE");
        assertThat(balances.path("business").isNull()).isTrue();
        assertThat(balances.path("totalExpense").isNull()).isTrue();
        JsonNode own = balances.path("members").path("items");
        assertThat(own.size()).isEqualTo(1);
        assertThat(own.get(0).path("status").stringValue()).isEqualTo("REMOVED");
        assertThat(own.get(0).path("netOutstanding").decimalValue()).isEqualByComparingTo("1000.00");

        create(bob, "after", groupId, claim(groupRevision(groupId), "5")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("GROUP_PERMISSION_DENIED"));
        // The removed employee's claim remains in the business liability that active members see.
        JsonNode full = data(mvc.perform(get(GROUPS + "/" + groupId + "/balances").header("Authorization", carol.bearer())));
        assertThat(full.path("business").path("totalLiability").decimalValue()).isEqualByComparingTo("1200.00");
        assertThat(ledgerSum(full)).isEqualByComparingTo("0");
    }

    @Test
    void archiveNeedsAnotherRepresentativeForEachClaimAndBlocksNewClaims() throws Exception {
        long groupId = createGroup(alice, "Office", "BUSINESS_EXPENSES");
        String code = createLink(alice, groupId);
        long b = join(bob, code);
        long revision = groupRevision(groupId);
        create(alice, "owner-claim", groupId, claim(revision, "100")).andExpect(status().isCreated());

        archive(alice, groupId).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("BUSINESS_REPRESENTATIVE_REQUIRED"));
        assertThat(jdbc.queryForObject("SELECT status FROM expense_groups WHERE id = ?", String.class, groupId))
                .isEqualTo("ACTIVE");

        send(post(GROUPS + "/" + groupId + "/members/" + b + "/role"), alice, null, Map.of(
                "expectedGroupRevision", groupRevision(groupId), "expectedMemberRevision", memberRevision(b),
                "role", "ADMIN")).andExpect(status().isOk());
        archive(alice, groupId).andExpect(status().isOk());

        create(bob, "archived", groupId, claim(groupRevision(groupId), "10")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("GROUP_ARCHIVED"));
        mvc.perform(get(GROUPS + "/" + groupId + "/balances").header("Authorization", bob.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.business.totalLiability").value(100.00));

        // An ordinary member's claim is represented by the owner, so archiving needs no extra admin.
        long other = createGroup(alice, "Shop", "BUSINESS_EXPENSES");
        join(carol, createLink(alice, other));
        create(carol, "member-claim", other, claim(groupRevision(other), "40")).andExpect(status().isCreated());
        archive(alice, other).andExpect(status().isOk());
    }

    @Test
    void businessClaimsStayOutOfSharedGroupsAndPersonalReports() throws Exception {
        long office = createGroup(alice, "Office", "BUSINESS_EXPENSES");
        long trip = createGroup(alice, "Trip", "SHARED_EXPENSES");
        long b = join(bob, createLink(alice, trip));
        join(bob, createLink(alice, office));
        Map<String, Long> before = personalCounts();
        create(bob, "claim", office, claim(groupRevision(office), "1000")).andExpect(status().isCreated());

        JsonNode tripBalances = data(mvc.perform(get(GROUPS + "/" + trip + "/balances").header("Authorization", bob.bearer())));
        assertThat(tripBalances.path("groupType").stringValue()).isEqualTo("SHARED_EXPENSES");
        assertThat(tripBalances.path("business").isNull()).isTrue();
        assertThat(tripBalances.path("expenseCount").longValue()).isZero();
        assertThat(decimals(tripBalances.path("members").path("items"), "netOutstanding")).containsOnly("0.00");
        mvc.perform(get(GROUPS + "/" + trip + "/positions").header("Authorization", bob.bearer()))
                .andExpect(jsonPath("$.data.totalElements").value(0));
        mvc.perform(get(GROUPS + "/" + trip + "/positions").param("membershipId", String.valueOf(b))
                .header("Authorization", alice.bearer())).andExpect(jsonPath("$.data.totalElements").value(0));
        assertThat(personalCounts()).isEqualTo(before);
        for (String path : List.of("/api/v1/dashboard/summary", "/api/v1/dashboard/monthly-summary?year=2026&month=1",
                "/api/v1/dashboard/outstanding", "/api/v1/dashboard/recent-transactions", "/api/v1/transactions"))
            assertThat(mvc.perform(get(path).header("Authorization", bob.bearer())).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString()).doesNotContain("Office").doesNotContain("1000");
    }

    // ---------------------------------------------------------------- helpers

    static Map<String, Object> claim(long revision, Object amount) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("expectedGroupRevision", revision);
        body.put("amount", amount instanceof String text ? new BigDecimal(text) : amount);
        body.put("transactionDate", "2026-01-10");
        body.put("description", "Client taxi");
        return body;
    }

    private static Map<String, Object> with(Map<String, Object> body, String field, Object value) {
        body.put(field, value);
        return body;
    }

    private BigDecimal ledgerSum(JsonNode balances) {
        BigDecimal sum = balances.path("business").path("netOutstanding").decimalValue();
        for (JsonNode row : balances.path("members").path("items")) sum = sum.add(row.path("netOutstanding").decimalValue());
        return sum;
    }

    private ResultActions create(Actor actor, String key, long groupId, Object body) throws Exception {
        return send(post(GROUPS + "/" + groupId + "/expenses"), actor, key, body);
    }

    private ResultActions archive(Actor owner, long groupId) throws Exception {
        return send(post(GROUPS + "/" + groupId + "/archive"), owner, null,
                Map.of("expectedRevision", groupRevision(groupId)));
    }

    private Actor actor(String username) throws Exception {
        User user = GroupIdentityTestSupport.createUser(users, passwords, "+91987652%04d".formatted(phone++));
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

    private String createLink(Actor manager, long groupId) throws Exception {
        return data(send(post(GROUPS + "/" + groupId + "/invite-links"), manager, null,
                Map.of("expectedGroupRevision", groupRevision(groupId), "clientRequestId", UUID.randomUUID().toString()))
                .andExpect(status().isCreated())).path("code").stringValue();
    }

    private long join(Actor actor, String code) throws Exception {
        return data(send(post("/api/v1/group-invite-links/accept"), actor, null, Map.of("code", code))
                .andExpect(status().isOk())).path("group").path("myMembership").path("id").longValue();
    }

    private long myMembership(Actor actor, long groupId) throws Exception {
        return data(mvc.perform(get(GROUPS + "/" + groupId).header("Authorization", actor.bearer())))
                .path("myMembership").path("id").longValue();
    }

    private long groupRevision(long groupId) {
        return jdbc.queryForObject("SELECT revision FROM expense_groups WHERE id = ?", Long.class, groupId);
    }

    private long memberRevision(long membershipId) {
        return jdbc.queryForObject("SELECT revision FROM group_memberships WHERE id = ?", Long.class, membershipId);
    }

    private Map<String, Long> personalCounts() {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String table : GroupExpenseTests.PERSONAL_TABLES)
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
