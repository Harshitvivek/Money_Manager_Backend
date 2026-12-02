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
        "app.features.group-reports=true"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GroupSettlementTests {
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

    // ---------------------------------------------------------------- shared

    @Test
    void workspaceShowsConfirmedPairBalanceAndOnlyTheCounterpartsDecisions() throws Exception {
        long group = createGroup(alice, "Trip", "SHARED_EXPENSES");
        long a = myMembership(alice, group);
        String code = createLink(alice, group);
        long b = join(bob, code);
        long c = join(carol, code);
        createShared(bob, group, "900", a, b);
        JsonNode pair = position(alice, group, a, b);
        long positionId = pair.path("positionId").longValue();
        long pending = data(propose(alice, "workspace-p", group, shared(pair, a, b, "200"))
                .andExpect(status().isCreated())).path("resourceId").longValue();
        for (Actor viewer : List.of(alice, bob)) {
            mvc.perform(get(GROUPS + "/" + group + "/positions/" + positionId).header("Authorization", viewer.bearer()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.amount").value(450.0));
        }
        mvc.perform(get(GROUPS + "/" + group + "/payment-decisions").header("Authorization", alice.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(0));
        mvc.perform(get(GROUPS + "/" + group + "/payment-decisions").header("Authorization", bob.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.items[0].settlementId").value(pending));
        mvc.perform(get(GROUPS + "/" + group + "/payment-decisions").header("Authorization", carol.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(0));
        respond(bob, "workspace-confirm", group, pending, "confirm", 0, pair).andExpect(status().isOk());
        for (Actor viewer : List.of(alice, bob)) {
            mvc.perform(get(GROUPS + "/" + group + "/positions/" + positionId).header("Authorization", viewer.bearer()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.amount").value(250.0));
        }
        mvc.perform(get(GROUPS + "/" + group + "/positions/" + positionId + "/activity?size=1")
                .header("Authorization", alice.bearer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.items[0].type").value("SETTLEMENT"))
                .andExpect(jsonPath("$.data.items[0].settlementId").value(pending));
        mvc.perform(get(GROUPS + "/" + group + "/positions/" + positionId + "/activity?page=1&size=1")
                .header("Authorization", alice.bearer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].type").value("EXPENSE_SHARE"));
        long correction = data(compensate(alice, "workspace-comp", group, pending, 0, "50")
                .andExpect(status().isCreated())).path("resourceId").longValue();
        mvc.perform(get(GROUPS + "/" + group + "/payment-decisions").header("Authorization", bob.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].kind").value("COMPENSATION"))
                .andExpect(jsonPath("$.data.items[0].id").value(correction));
        compensationRespond(bob, "workspace-reject", group, correction, "reject", 0, 0).andExpect(status().isOk());
        mvc.perform(get(GROUPS + "/" + group + "/payment-decisions").header("Authorization", bob.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(0));
        assertThat(position(alice, group, a, b).path("amount").decimalValue()).isEqualByComparingTo("250");
        long acceptedCorrection = data(compensate(alice, "workspace-comp-accepted", group, pending, 0, "50")
                .andExpect(status().isCreated())).path("resourceId").longValue();
        compensationRespond(bob, "workspace-comp-confirm", group, acceptedCorrection, "confirm", 0, 0).andExpect(status().isOk());
        mvc.perform(get(GROUPS + "/" + group + "/positions/" + positionId + "/activity?size=1")
                .header("Authorization", alice.bearer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].type").value("COMPENSATION"))
                .andExpect(jsonPath("$.data.items[0].settlementId").value(pending));
        assertThat(position(alice, group, a, b).path("amount").decimalValue()).isEqualByComparingTo("300");
        send(post(GROUPS + "/" + group + "/members/" + b + "/remove"), alice, null, Map.of(
                "expectedGroupRevision", groupRevision(group), "expectedMemberRevision", memberRevision(b)))
                .andExpect(status().isOk());
        mvc.perform(get(GROUPS + "/" + group + "/positions/" + positionId + "/activity")
                .header("Authorization", bob.bearer())).andExpect(status().isOk());
        JsonNode formerBalance = position(bob, group, b, a);
        long formerProposal = data(propose(alice, "workspace-former", group, shared(formerBalance, a, b, "100"))
                .andExpect(status().isCreated())).path("resourceId").longValue();
        mvc.perform(get(GROUPS + "/" + group + "/payment-decisions?size=1").header("Authorization", bob.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.items[0].settlementId").value(formerProposal));
        respond(bob, "workspace-former-confirm", group, formerProposal, "confirm", 0, formerBalance).andExpect(status().isOk());
        assertThat(position(bob, group, b, a).path("amount").decimalValue()).isEqualByComparingTo("200");
        mvc.perform(get(GROUPS + "/" + group + "/payment-decisions").header("Authorization", dave.bearer()))
                .andExpect(status().isNotFound());
        createShared(carol, group, "100", a, c);
        long other = position(alice, group, a, c).path("positionId").longValue();
        mvc.perform(get(GROUPS + "/" + group + "/positions/" + other + "/activity")
                .header("Authorization", bob.bearer())).andExpect(status().isNotFound());
        mvc.perform(get(GROUPS + "/" + group + "/positions/" + other)
                .header("Authorization", bob.bearer())).andExpect(status().isNotFound());
    }

    @Test
    void eitherSharedPartyProposesOnlyTheCounterpartConfirmsAndBalancesMoveOnce() throws Exception {
        long groupId = createGroup(alice, "Trip", "SHARED_EXPENSES");
        String code = createLink(alice, groupId);
        long a = myMembership(alice, groupId);
        long b = join(bob, code);
        long c = join(carol, code);
        Map<String, Long> personal = personalCounts();
        createShared(bob, groupId, "900", a, b, c);
        JsonNode ab = position(alice, groupId, a, b);
        assertThat(ab.path("amount").decimalValue()).isEqualByComparingTo("300.00");
        int events = count("group_financial_events");

        // The debtor proposes; the proposal alone changes no balance and writes no financial event.
        JsonNode ack = data(propose(alice, "p1", groupId, shared(ab, a, b, "100")).andExpect(status().isCreated()));
        assertThat(ack.path("resourceType").stringValue()).isEqualTo("GROUP_SETTLEMENT");
        assertThat(ack.path("revision").longValue()).isZero();
        assertThat(ack.path("receiptId").isNull()).isTrue();
        long s1 = ack.path("resourceId").longValue();
        assertThat(count("group_financial_events")).isEqualTo(events);
        assertThat(nets(alice, groupId)).containsExactly("-300.00", "600.00", "-300.00");

        // Nobody confirms their own proposal; a third member is not a party; only the proposer cancels.
        respond(alice, "x1", groupId, s1, "confirm", 0, ab).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("SELF_CONFIRMATION_FORBIDDEN"));
        respond(carol, "x2", groupId, s1, "confirm", 0, ab).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("SETTLEMENT_PARTY_REQUIRED"));
        respond(bob, "x3", groupId, s1, "cancel", 0, ab).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("SETTLEMENT_PARTY_REQUIRED"));
        respond(bob, "x4", groupId, s1, "confirm", 1, ab).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("REVISION_CONFLICT"));
        respond(bob, "x5", groupId, s1, "confirm", 0, ab.path("revision").longValue() + 1)
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("POSITION_STALE"));

        JsonNode confirmed = data(respond(bob, "c1", groupId, s1, "confirm", 0, ab).andExpect(status().isOk()));
        assertThat(confirmed.path("revision").longValue()).isEqualTo(1);
        assertThat(confirmed.path("receiptId").isNumber()).isTrue();
        mvc.perform(post("/api/v1/financial-write-recovery/resolve").header("Authorization", bob.bearer())
                .header("Idempotency-Key", "c1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outcome").value("RECORDED"));
        JsonNode replay = data(respond(bob, "c1", groupId, s1, "confirm", 0, ab).andExpect(status().isOk()));
        assertThat(replay.path("receiptId").longValue()).isEqualTo(confirmed.path("receiptId").longValue());
        respond(bob, "c1", groupId, s1, "confirm", 1, ab).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_PAYLOAD_MISMATCH"));
        assertThat(count("group_settlement_receipts")).isEqualTo(1);
        assertThat(nets(alice, groupId)).containsExactly("-200.00", "500.00", "-300.00");
        assertThat(count("group_financial_events")).isEqualTo(events + 1);
        respond(bob, "c1-again", groupId, s1, "confirm", 0, ab).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("SETTLEMENT_STATE_INVALID"));

        // The creditor proposes the rest; the debtor confirms. Overpayment and the wrong direction are rejected.
        ab = position(alice, groupId, a, b);
        propose(bob, "over", groupId, shared(ab, a, b, "200.01")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("SETTLEMENT_EXCEEDS_BALANCE"));
        propose(bob, "wrong", groupId, shared(ab, b, a, "10")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("SETTLEMENT_EXCEEDS_BALANCE"));
        propose(carol, "outsider", groupId, shared(ab, a, b, "10")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("SETTLEMENT_PARTY_REQUIRED"));
        long s2 = data(propose(bob, "p2", groupId, shared(ab, a, b, "200")).andExpect(status().isCreated()))
                .path("resourceId").longValue();
        respond(alice, "c2", groupId, s2, "confirm", 0, ab).andExpect(status().isOk());
        assertThat(nets(alice, groupId)).containsExactly("0.00", "300.00", "-300.00");
        assertThat(sum(balances(alice, groupId))).isEqualByComparingTo("0");
        assertThat(position(alice, groupId, a, b).path("amount").decimalValue()).isEqualByComparingTo("0");
        // Paid history is unchanged: settlements are not expenses.
        JsonNode balances = balances(alice, groupId);
        assertThat(balances.path("totalExpense").decimalValue()).isEqualByComparingTo("900.00");
        assertThat(decimals(balances.path("members").path("items"), "lifetimePaid"))
                .containsExactly("0.00", "900.00", "0.00");

        // Reject by the counterpart; cancel by the proposer; neither changes balances.
        JsonNode cb = position(alice, groupId, b, c);
        long s3 = data(propose(carol, "p3", groupId, shared(cb, c, b, "100")).andExpect(status().isCreated()))
                .path("resourceId").longValue();
        respond(carol, "r-self", groupId, s3, "reject", 0, cb).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("SELF_CONFIRMATION_FORBIDDEN"));
        respond(bob, "r1", groupId, s3, "reject", 0, cb).andExpect(status().isOk());
        respond(bob, "r1-c", groupId, s3, "confirm", 1, cb).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("SETTLEMENT_STATE_INVALID"));
        long s4 = data(propose(carol, "p4", groupId, shared(cb, c, b, "100")).andExpect(status().isCreated()))
                .path("resourceId").longValue();
        respond(carol, "cancel", groupId, s4, "cancel", 0, cb).andExpect(status().isOk());
        assertThat(nets(alice, groupId)).containsExactly("0.00", "300.00", "-300.00");

        // Detail: one immutable receipt with the oldest-first lot it paid and the full transition history.
        JsonNode detail = settlement(bob, groupId, s1);
        assertThat(detail.path("state").stringValue()).isEqualTo("CONFIRMED");
        assertThat(detail.path("proposer").path("membershipId").longValue()).isEqualTo(a);
        assertThat(detail.path("debtor").path("membershipId").longValue()).isEqualTo(a);
        assertThat(detail.path("creditor").path("username").stringValue()).isEqualTo("bob");
        assertThat(detail.path("receipt").path("amount").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(detail.path("receipt").path("allocations").get(0).path("kind").stringValue()).isEqualTo("SETTLED_LOT");
        assertThat(detail.path("receipt").path("allocations").get(0).path("sourceEventType").stringValue())
                .isEqualTo("EXPENSE_SHARE");
        assertThat(detail.path("compensationHead").path("uncompensatedAmount").decimalValue())
                .isEqualByComparingTo("100.00");
        assertThat(states(detail.path("history"))).containsExactly("PENDING", "CONFIRMED");
        assertThat(settlement(alice, groupId, s3).path("state").stringValue()).isEqualTo("REJECTED");
        assertThat(settlement(alice, groupId, s4).path("state").stringValue()).isEqualTo("CANCELLED");
        JsonNode list = data(mvc.perform(get(GROUPS + "/" + groupId + "/settlements?state=CONFIRMED")
                .header("Authorization", carol.bearer())).andExpect(status().isOk()));
        assertThat(ids(list.path("items"), "id")).containsExactly(s2, s1);
        mvc.perform(get(GROUPS + "/" + groupId + "/settlements?state=DONE").header("Authorization", carol.bearer()))
                .andExpect(status().isBadRequest());
        // Personal ledgers are never touched.
        assertThat(personalCounts()).isEqualTo(personal);
    }

    @Test
    void competingProposalsReserveNothingAndTwoConcurrentConfirmsAppendOnce() throws Exception {
        long groupId = createGroup(alice, "Trip", "SHARED_EXPENSES");
        long a = myMembership(alice, groupId);
        long b = join(bob, createLink(alice, groupId));
        createShared(bob, groupId, "600", a, b);
        JsonNode ab = position(alice, groupId, a, b);
        long s1 = data(propose(alice, "p1", groupId, shared(ab, a, b, "300")).andExpect(status().isCreated()))
                .path("resourceId").longValue();
        long s2 = data(propose(bob, "p2", groupId, shared(ab, a, b, "200")).andExpect(status().isCreated()))
                .path("resourceId").longValue();

        List<Integer> statuses = race(List.of(
                () -> respond(bob, "race-1", groupId, s1, "confirm", 0, ab).andReturn().getResponse().getStatus(),
                () -> respond(bob, "race-2", groupId, s1, "confirm", 0, ab).andReturn().getResponse().getStatus()));
        assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        assertThat(count("group_settlement_receipts")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM group_financial_events WHERE event_type = 'SETTLEMENT'",
                Integer.class)).isEqualTo(1);
        assertThat(nets(alice, groupId)).containsExactly("0.00", "0.00");

        // The competing proposal was invalidated by the confirmation, not reserved against.
        JsonNode other = settlement(alice, groupId, s2);
        assertThat(other.path("state").stringValue()).isEqualTo("INVALIDATED");
        assertThat(other.path("invalidationCause").stringValue()).isEqualTo("SETTLEMENT_CONFIRMED");
        assertThat(other.path("history").get(1).path("actorMembershipId").isNull()).isTrue();
        respond(alice, "late", groupId, s2, "confirm", 1, position(alice, groupId, a, b))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("SETTLEMENT_STATE_INVALID"));
    }

    @Test
    void retriesReplayAndChangedPayloadsConflict() throws Exception {
        long groupId = createGroup(alice, "Trip", "SHARED_EXPENSES");
        long a = myMembership(alice, groupId);
        long b = join(bob, createLink(alice, groupId));
        createShared(bob, groupId, "600", a, b);
        JsonNode ab = position(alice, groupId, a, b);
        propose(alice, null, groupId, shared(ab, a, b, "100")).andExpect(status().isBadRequest());
        JsonNode first = data(propose(alice, "same", groupId, shared(ab, a, b, "100")).andExpect(status().isCreated()));
        JsonNode again = data(propose(alice, "same", groupId, shared(ab, a, b, "100")).andExpect(status().isCreated()));
        assertThat(again).isEqualTo(first);
        assertThat(count("group_settlements")).isEqualTo(1);
        propose(alice, "same", groupId, shared(ab, a, b, "100.01")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_PAYLOAD_MISMATCH"));

        long id = first.path("resourceId").longValue();
        JsonNode confirm = data(respond(bob, "ok", groupId, id, "confirm", 0, ab).andExpect(status().isOk()));
        assertThat(data(respond(bob, "ok", groupId, id, "confirm", 0, ab).andExpect(status().isOk())))
                .isEqualTo(confirm);
        assertThat(count("group_settlement_receipts")).isEqualTo(1);
        respond(bob, "ok", groupId, id, "confirm", 1, ab).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_PAYLOAD_MISMATCH"));

        // Strict bodies: shared and business shapes cannot be mixed, amounts must be exact positive JSON numbers.
        Map<String, Object> mixed = shared(ab, a, b, "10");
        mixed.put("direction", "BUSINESS_TO_EMPLOYEE");
        propose(alice, "m1", groupId, mixed).andExpect(status().isBadRequest());
        Map<String, Object> text = shared(ab, a, b, "10");
        text.put("amount", "10");
        propose(alice, "m2", groupId, text).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.amount").exists());
        propose(alice, "m3", groupId, shared(ab, a, b, "-1")).andExpect(status().isBadRequest());
        propose(alice, "m4", groupId, shared(ab, a, b, "1.001")).andExpect(status().isBadRequest());
    }

    @Test
    void correctionsInvalidatePendingProposalsAndAPaidDebtBecomesAReverseCredit() throws Exception {
        long groupId = createGroup(alice, "Dinner", "SHARED_EXPENSES");
        long a = myMembership(alice, groupId);
        long b = join(bob, createLink(alice, groupId));
        long expense = createExact(bob, groupId, "1200", Map.of(a, "600", b, "600"));
        JsonNode ab = position(alice, groupId, a, b);
        long s1 = data(propose(alice, "p1", groupId, shared(ab, a, b, "600")).andExpect(status().isCreated()))
                .path("resourceId").longValue();
        // An unrelated pending proposal on the same pair goes stale when the author corrects the expense.
        long stale = data(propose(bob, "p-stale", groupId, shared(ab, a, b, "50")).andExpect(status().isCreated()))
                .path("resourceId").longValue();
        correct(bob, "fix-0", groupId, expense, 0, exactReplacement("1200", Map.of(a, "650", b, "550")))
                .andExpect(status().isOk());
        JsonNode invalidated = settlement(alice, groupId, s1);
        assertThat(invalidated.path("state").stringValue()).isEqualTo("INVALIDATED");
        assertThat(invalidated.path("invalidationCause").stringValue()).isEqualTo("EXPENSE_CHANGED");
        assertThat(settlement(alice, groupId, stale).path("state").stringValue()).isEqualTo("INVALIDATED");
        respond(bob, "late", groupId, s1, "confirm", 0, position(alice, groupId, a, b))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("SETTLEMENT_STATE_INVALID"));

        // Settle the corrected 650 in full, then the author lowers Alice's share to 400: Bob owes her 250 back.
        ab = position(alice, groupId, a, b);
        long paid = data(propose(alice, "p2", groupId, shared(ab, a, b, "650")).andExpect(status().isCreated()))
                .path("resourceId").longValue();
        respond(bob, "c2", groupId, paid, "confirm", 0, ab).andExpect(status().isOk());
        assertThat(nets(alice, groupId)).containsExactly("0.00", "0.00");
        correct(bob, "fix-1", groupId, expense, 1, exactReplacement("1200", Map.of(a, "400", b, "800")))
                .andExpect(status().isOk());
        assertThat(nets(alice, groupId)).containsExactly("250.00", "-250.00");
        ab = position(alice, groupId, a, b);
        assertThat(ab.path("debtor").path("membershipId").longValue()).isEqualTo(b);
        assertThat(ab.path("amount").decimalValue()).isEqualByComparingTo("250.00");
        // The confirmed receipt is preserved unchanged.
        JsonNode receipt = settlement(alice, groupId, paid);
        assertThat(receipt.path("state").stringValue()).isEqualTo("CONFIRMED");
        assertThat(receipt.path("receipt").path("amount").decimalValue()).isEqualByComparingTo("650.00");

        // A pending reverse-credit proposal goes stale on another correction, then the remaining credit is settled.
        long reverse = data(propose(alice, "p3", groupId, shared(ab, b, a, "250")).andExpect(status().isCreated()))
                .path("resourceId").longValue();
        correct(bob, "fix-2", groupId, expense, 2, exactReplacement("1200", Map.of(a, "450", b, "750")))
                .andExpect(status().isOk());
        assertThat(settlement(alice, groupId, reverse).path("invalidationCause").stringValue())
                .isEqualTo("EXPENSE_CHANGED");
        ab = position(alice, groupId, a, b);
        assertThat(ab.path("amount").decimalValue()).isEqualByComparingTo("200.00");
        propose(alice, "p4-over", groupId, shared(ab, b, a, "250")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("SETTLEMENT_EXCEEDS_BALANCE"));
        long last = data(propose(alice, "p4", groupId, shared(ab, b, a, "200")).andExpect(status().isCreated()))
                .path("resourceId").longValue();
        respond(bob, "c4", groupId, last, "confirm", 0, ab).andExpect(status().isOk());
        assertThat(nets(alice, groupId)).containsExactly("0.00", "0.00");

        // Provenance: the reverse credit came from the first adjustment, already netted by the second one.
        JsonNode allocations = settlement(bob, groupId, last).path("receipt").path("allocations");
        assertThat(allocations.size()).isEqualTo(2);
        assertThat(allocations.get(0).path("kind").stringValue()).isEqualTo("SETTLED_LOT");
        assertThat(allocations.get(0).path("amount").decimalValue()).isEqualByComparingTo("200.00");
        assertThat(allocations.get(0).path("expenseRevision").longValue()).isEqualTo(2);
        assertThat(allocations.get(1).path("kind").stringValue()).isEqualTo("NETTING_OFFSET");
        assertThat(allocations.get(1).path("lotEventId").longValue())
                .isEqualTo(allocations.get(0).path("sourceEventId").longValue());
        assertThat(allocations.get(1).path("amount").decimalValue()).isEqualByComparingTo("50.00");
        assertThat(allocations.get(1).path("expenseRevision").longValue()).isEqualTo(3);
        assertThat(balances(alice, groupId).path("totalExpense").decimalValue()).isEqualByComparingTo("1200.00");
    }

    @Test
    void reversalAfterSettlementLeavesAReverseCreditAndFormerMembersSettleTheirOwnHistory() throws Exception {
        long groupId = createGroup(alice, "Flat", "SHARED_EXPENSES");
        String code = createLink(alice, groupId);
        long a = myMembership(alice, groupId);
        long b = join(bob, code);
        long c = join(carol, code);
        long expense = createShared(bob, groupId, "300", b, c);
        createShared(alice, groupId, "200", a, b);
        JsonNode bc = position(alice, groupId, b, c);
        long paid = data(propose(carol, "p1", groupId, shared(bc, c, b, "150")).andExpect(status().isCreated()))
                .path("resourceId").longValue();
        respond(bob, "c1", groupId, paid, "confirm", 0, bc).andExpect(status().isOk());
        send(post(GROUPS + "/" + groupId + "/expenses/" + expense + "/reverse"), bob, "rev", Map.of(
                "expectedGroupRevision", groupRevision(groupId), "expectedRevision", 0, "reason", "Wrong group"))
                .andExpect(status().isOk());
        bc = position(alice, groupId, b, c);
        assertThat(bc.path("debtor").path("membershipId").longValue()).isEqualTo(b);
        assertThat(bc.path("amount").decimalValue()).isEqualByComparingTo("150.00");

        // Carol leaves with the credit still open; she can settle it but sees nothing else.
        send(post(GROUPS + "/" + groupId + "/leave"), carol, null, Map.of("expectedGroupRevision",
                groupRevision(groupId), "expectedMemberRevision", memberRevision(c))).andExpect(status().isOk());
        JsonNode ab = position(alice, groupId, a, b);
        long unrelated = data(propose(bob, "p-ab", groupId, shared(ab, b, a, "100")).andExpect(status().isCreated()))
                .path("resourceId").longValue();
        mvc.perform(get(GROUPS + "/" + groupId + "/settlements/" + unrelated).header("Authorization", carol.bearer()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("GROUP_SETTLEMENT_NOT_FOUND"));
        respond(carol, "x", groupId, unrelated, "confirm", 0, ab).andExpect(status().isNotFound());
        long back = data(propose(carol, "p2", groupId, shared(bc, b, c, "150")).andExpect(status().isCreated()))
                .path("resourceId").longValue();
        respond(bob, "c2", groupId, back, "confirm", 0, bc).andExpect(status().isOk());
        assertThat(position(alice, groupId, b, c).path("amount").decimalValue()).isEqualByComparingTo("0");
        JsonNode mine = data(mvc.perform(get(GROUPS + "/" + groupId + "/settlements")
                .header("Authorization", carol.bearer())).andExpect(status().isOk()));
        assertThat(ids(mine.path("items"), "id")).containsExactly(back, paid);
    }

    // ---------------------------------------------------------------- business

    @Test
    void businessReimbursementNeedsAnIndependentCounterpartInEitherDirection() throws Exception {
        long groupId = createGroup(alice, "Office", "BUSINESS_EXPENSES");
        String code = createLink(alice, groupId);
        long b = join(bob, code);
        long c = join(carol, code);
        Map<String, Long> personal = personalCounts();
        createClaim(bob, groupId, "1000");
        JsonNode claim = claimPosition(alice, groupId, b);

        // Employee proposes; only an owner/admin other than the employee responds for the business.
        long s1 = data(propose(bob, "p1", groupId, business(claim, b, "BUSINESS_TO_EMPLOYEE", "400"))
                .andExpect(status().isCreated())).path("resourceId").longValue();
        mvc.perform(get(GROUPS + "/" + groupId + "/payment-decisions").header("Authorization", alice.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1));
        mvc.perform(get(GROUPS + "/" + groupId + "/payment-decisions").header("Authorization", bob.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(0));
        mvc.perform(get(GROUPS + "/" + groupId + "/payment-decisions").header("Authorization", carol.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(0));
        assertThat(settlement(alice, groupId, s1).path("proposer").path("representedParty").stringValue())
                .isEqualTo("MEMBER");
        assertThat(settlement(alice, groupId, s1).path("debtor").path("kind").stringValue()).isEqualTo("BUSINESS");
        respond(bob, "x1", groupId, s1, "confirm", 0, claim).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("SELF_CONFIRMATION_FORBIDDEN"));
        respond(carol, "x2", groupId, s1, "confirm", 0, claim).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("SETTLEMENT_PARTY_REQUIRED"));
        JsonNode beforeConfirmation = data(mvc.perform(get(GROUPS + "/" + groupId + "/reports/summary")
                .param("fromDate", "2026-01-01").param("toDate", "2026-12-31")
                .header("Authorization", alice.bearer())).andExpect(status().isOk()));
        assertThat(beforeConfirmation.path("business").path("businessSpend").decimalValue())
                .isEqualByComparingTo("1000.00");
        assertThat(beforeConfirmation.path("business").path("reimbursements").decimalValue())
                .isEqualByComparingTo("0.00");
        respond(alice, "c1", groupId, s1, "confirm", 0, claim).andExpect(status().isOk());
        JsonNode afterConfirmation = data(mvc.perform(get(GROUPS + "/" + groupId + "/reports/summary")
                .param("fromDate", "2026-01-01").param("toDate", "2026-12-31")
                .header("Authorization", alice.bearer())).andExpect(status().isOk()));
        assertThat(afterConfirmation.path("totalExpense").decimalValue()).isEqualByComparingTo("1000.00");
        assertThat(afterConfirmation.path("totalPaid").decimalValue()).isEqualByComparingTo("1000.00");
        assertThat(afterConfirmation.path("business").path("reimbursements").decimalValue())
                .isEqualByComparingTo("400.00");
        assertThat(afterConfirmation.path("business").path("netReimbursed").decimalValue())
                .isEqualByComparingTo("400.00");
        JsonNode balances = balances(alice, groupId);
        assertThat(balances.path("business").path("totalLiability").decimalValue()).isEqualByComparingTo("600.00");
        assertThat(businessSum(balances)).isEqualByComparingTo("0");
        assertThat(balances.path("totalExpense").decimalValue()).isEqualByComparingTo("1000.00");

        // A representative proposes; only the employee confirms.
        claim = claimPosition(alice, groupId, b);
        propose(carol, "outsider", groupId, business(claim, b, "BUSINESS_TO_EMPLOYEE", "1"))
                .andExpect(status().isForbidden());
        propose(alice, "over", groupId, business(claim, b, "BUSINESS_TO_EMPLOYEE", "600.01"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("SETTLEMENT_EXCEEDS_BALANCE"));
        propose(alice, "wrong", groupId, business(claim, b, "EMPLOYEE_TO_BUSINESS", "1"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("SETTLEMENT_EXCEEDS_BALANCE"));
        long s2 = data(propose(alice, "p2", groupId, business(claim, b, "BUSINESS_TO_EMPLOYEE", "600"))
                .andExpect(status().isCreated())).path("resourceId").longValue();
        assertThat(settlement(bob, groupId, s2).path("proposer").path("representedParty").stringValue())
                .isEqualTo("BUSINESS");
        respond(alice, "x3", groupId, s2, "confirm", 0, claim).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("SELF_CONFIRMATION_FORBIDDEN"));
        respond(carol, "x4", groupId, s2, "confirm", 0, claim).andExpect(status().isForbidden());
        respond(bob, "c2", groupId, s2, "confirm", 0, claim).andExpect(status().isOk());
        balances = balances(alice, groupId);
        assertThat(balances.path("business").path("totalLiability").decimalValue()).isEqualByComparingTo("0");
        assertThat(businessSum(balances)).isEqualByComparingTo("0");
        // Reimbursement is not a second expense and writes no personal record.
        assertThat(balances.path("totalExpense").decimalValue()).isEqualByComparingTo("1000.00");
        assertThat(personalCounts()).isEqualTo(personal);

        // Shared-pair fields are rejected on a business position.
        propose(bob, "shape", groupId, shared(claim, b, c, "1")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.employeeMembershipId").exists());

        long expenseId = jdbc.queryForObject("SELECT id FROM group_expenses WHERE group_id = ?", Long.class, groupId);
        createClaim(carol, groupId, "250");
        correct(bob, "claim-credit", groupId, expenseId, 0,
                Map.of("amount", new BigDecimal("700"), "transactionDate", "2026-01-10", "description", "Taxi"))
                .andExpect(status().isOk());
        balances = balances(alice, groupId);
        assertThat(balances.path("business").path("totalLiability").decimalValue()).isEqualByComparingTo("250");
        assertThat(balances.path("business").path("totalReceivable").decimalValue()).isEqualByComparingTo("300");
        assertThat(balances.path("business").path("netOutstanding").decimalValue()).isEqualByComparingTo("50");
        assertThat(businessSum(balances)).isEqualByComparingTo("0");
    }

    @Test
    void ownReimbursementNeedsAnotherRepresentativeAndFormerEmployeesStillSettle() throws Exception {
        long groupId = createGroup(alice, "Office", "BUSINESS_EXPENSES");
        String code = createLink(alice, groupId);
        long a = myMembership(alice, groupId);
        long c = join(carol, code);
        long d = join(dave, code);
        createClaim(alice, groupId, "500");
        JsonNode own = claimPosition(alice, groupId, a);
        propose(alice, "sole", groupId, business(own, a, "BUSINESS_TO_EMPLOYEE", "500")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("BUSINESS_REPRESENTATIVE_REQUIRED"));

        makeAdmin(alice, groupId, c);
        long s1 = data(propose(alice, "own", groupId, business(own, a, "BUSINESS_TO_EMPLOYEE", "500"))
                .andExpect(status().isCreated())).path("resourceId").longValue();
        respond(dave, "x", groupId, s1, "confirm", 0, own).andExpect(status().isForbidden());
        respond(carol, "c1", groupId, s1, "confirm", 0, own).andExpect(status().isOk());

        // An admin claimant cannot confirm their own reimbursement either way.
        createClaim(carol, groupId, "200");
        JsonNode carolClaim = claimPosition(alice, groupId, c);
        long s2 = data(propose(carol, "p2", groupId, business(carolClaim, c, "BUSINESS_TO_EMPLOYEE", "200"))
                .andExpect(status().isCreated())).path("resourceId").longValue();
        respond(carol, "x2", groupId, s2, "confirm", 0, carolClaim).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("SELF_CONFIRMATION_FORBIDDEN"));
        // A competing representative proposal is not reserved and is invalidated by the confirmation.
        long s3 = data(propose(alice, "p3", groupId, business(carolClaim, c, "BUSINESS_TO_EMPLOYEE", "100"))
                .andExpect(status().isCreated())).path("resourceId").longValue();
        respond(alice, "c2", groupId, s2, "confirm", 0, carolClaim).andExpect(status().isOk());
        assertThat(settlement(carol, groupId, s3).path("invalidationCause").stringValue())
                .isEqualTo("SETTLEMENT_CONFIRMED");

        // Archive needs a representative other than each employee with an uncompensated receipt.
        demote(alice, groupId, c);
        archive(alice, groupId).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("BUSINESS_REPRESENTATIVE_REQUIRED"));
        makeAdmin(alice, groupId, c);

        // A removed employee keeps settlement access to their own claim, and so does an archived group.
        createClaim(dave, groupId, "300");
        send(post(GROUPS + "/" + groupId + "/members/" + d + "/remove"), alice, null, Map.of(
                "expectedGroupRevision", groupRevision(groupId), "expectedMemberRevision", memberRevision(d)))
                .andExpect(status().isOk());
        archive(alice, groupId).andExpect(status().isOk());
        JsonNode daveClaim = claimPosition(alice, groupId, d);
        long s4 = data(propose(dave, "p4", groupId, business(daveClaim, d, "BUSINESS_TO_EMPLOYEE", "300"))
                .andExpect(status().isCreated())).path("resourceId").longValue();
        respond(carol, "c4", groupId, s4, "confirm", 0, daveClaim).andExpect(status().isOk());
        JsonNode balances = balances(alice, groupId);
        assertThat(balances.path("business").path("totalLiability").decimalValue()).isEqualByComparingTo("0");
        assertThat(businessSum(balances)).isEqualByComparingTo("0");
        JsonNode mine = data(mvc.perform(get(GROUPS + "/" + groupId + "/settlements")
                .header("Authorization", dave.bearer())).andExpect(status().isOk()));
        assertThat(ids(mine.path("items"), "id")).containsExactly(s4);
        mvc.perform(get(GROUPS + "/" + groupId + "/settlements/" + s1).header("Authorization", dave.bearer()))
                .andExpect(status().isNotFound());
    }

    // ---------------------------------------------------------------- compensation

    @Test
    void compensationIsCappedCounterpartConfirmedAndAppendsAnOffset() throws Exception {
        long groupId = createGroup(alice, "Trip", "SHARED_EXPENSES");
        String code = createLink(alice, groupId);
        long a = myMembership(alice, groupId);
        long b = join(bob, code);
        join(carol, code);
        createShared(bob, groupId, "600", a, b);
        JsonNode ab = position(alice, groupId, a, b);
        long pending = data(propose(alice, "p0", groupId, shared(ab, a, b, "300")).andExpect(status().isCreated()))
                .path("resourceId").longValue();
        compensate(alice, "early", groupId, pending, 0, "10").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("SETTLEMENT_STATE_INVALID"));
        respond(bob, "c0", groupId, pending, "confirm", 0, ab).andExpect(status().isOk());
        long receiptId = settlement(alice, groupId, pending).path("receipt").path("id").longValue();

        compensate(alice, "big", groupId, pending, 0, "300.01").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("COMPENSATION_EXCEEDS_RECEIPT"));
        compensate(alice, "rev", groupId, pending, 1, "10").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("REVISION_CONFLICT"));
        send(post(GROUPS + "/" + groupId + "/settlements/" + pending + "/compensations"), alice, "noreason",
                Map.of("expectedReceiptRevision", 0, "amount", new BigDecimal("10"), "transactionDate", "2026-01-12"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.reason").exists());
        compensate(carol, "outsider", groupId, pending, 0, "10").andExpect(status().isForbidden());

        // Two competing compensations: confirming one invalidates the other; the balance reopens by its amount.
        JsonNode ack = data(compensate(alice, "k1", groupId, pending, 0, "100").andExpect(status().isCreated()));
        assertThat(ack.path("resourceType").stringValue()).isEqualTo("SETTLEMENT_COMPENSATION");
        long k1 = ack.path("resourceId").longValue();
        long k2 = data(compensate(bob, "k2", groupId, pending, 0, "250").andExpect(status().isCreated()))
                .path("resourceId").longValue();
        assertThat(nets(alice, groupId)).containsExactly("0.00", "0.00", "0.00");
        compensationRespond(alice, "x1", groupId, k1, "confirm", 0, 0).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("SELF_CONFIRMATION_FORBIDDEN"));
        compensationRespond(carol, "x2", groupId, k1, "confirm", 0, 0).andExpect(status().isForbidden());
        compensationRespond(bob, "c1", groupId, k1, "confirm", 0, 0).andExpect(status().isOk());
        assertThat(nets(alice, groupId)).containsExactly("-100.00", "100.00", "0.00");
        JsonNode competitor = compensation(alice, groupId, k2);
        assertThat(competitor.path("state").stringValue()).isEqualTo("INVALIDATED");
        assertThat(competitor.path("invalidationCause").stringValue()).isEqualTo("COMPENSATION_CONFIRMED");
        compensationRespond(alice, "late", groupId, k2, "confirm", 1, 1).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("SETTLEMENT_STATE_INVALID"));

        // A pending settlement on the position is invalidated by a confirmed compensation.
        ab = position(alice, groupId, a, b);
        long settle = data(propose(alice, "p1", groupId, shared(ab, a, b, "100")).andExpect(status().isCreated()))
                .path("resourceId").longValue();
        long k3 = data(compensate(bob, "k3", groupId, pending, 1, "200").andExpect(status().isCreated()))
                .path("resourceId").longValue();
        compensationRespond(alice, "c3", groupId, k3, "confirm", 0, 1).andExpect(status().isOk());
        assertThat(settlement(alice, groupId, settle).path("invalidationCause").stringValue())
                .isEqualTo("COMPENSATION_CONFIRMED");
        assertThat(nets(alice, groupId)).containsExactly("-300.00", "300.00", "0.00");
        compensate(bob, "k4", groupId, pending, 2, "0.01").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("COMPENSATION_EXCEEDS_RECEIPT"));

        // The original receipt is never edited; the head records what was compensated.
        JsonNode detail = settlement(alice, groupId, pending);
        assertThat(detail.path("state").stringValue()).isEqualTo("CONFIRMED");
        assertThat(detail.path("receipt").path("amount").decimalValue()).isEqualByComparingTo("300.00");
        assertThat(detail.path("compensationHead").path("revision").longValue()).isEqualTo(2);
        assertThat(detail.path("compensationHead").path("uncompensatedAmount").decimalValue())
                .isEqualByComparingTo("0");
        assertThat(states(detail.path("compensations"))).containsExactly("CONFIRMED", "INVALIDATED", "CONFIRMED");
        assertThat(jdbc.queryForObject("SELECT amount FROM group_settlement_receipts WHERE id = ?", BigDecimal.class,
                receiptId)).isEqualByComparingTo("300.00");
        assertThat(jdbc.queryForList("SELECT event_type FROM group_financial_events WHERE position_id = ? ORDER BY id",
                String.class, ab.path("positionId").longValue()))
                .containsExactly("EXPENSE_SHARE", "SETTLEMENT", "COMPENSATION", "COMPENSATION");

        // Reject and cancel work for compensations too.
        ab = position(alice, groupId, a, b);
        long again = data(propose(alice, "p2", groupId, shared(ab, a, b, "300")).andExpect(status().isCreated()))
                .path("resourceId").longValue();
        respond(bob, "c2", groupId, again, "confirm", 0, ab).andExpect(status().isOk());
        long k5 = data(compensate(alice, "k5", groupId, again, 0, "50").andExpect(status().isCreated()))
                .path("resourceId").longValue();
        compensationRespond(bob, "cancel-x", groupId, k5, "cancel", 0, 0).andExpect(status().isForbidden());
        compensationRespond(bob, "reject", groupId, k5, "reject", 0, 0).andExpect(status().isOk());
        long k6 = data(compensate(alice, "k6", groupId, again, 0, "50").andExpect(status().isCreated()))
                .path("resourceId").longValue();
        compensationRespond(alice, "cancel", groupId, k6, "cancel", 0, 0).andExpect(status().isOk());
        assertThat(compensation(bob, groupId, k5).path("state").stringValue()).isEqualTo("REJECTED");
        assertThat(compensation(bob, groupId, k6).path("state").stringValue()).isEqualTo("CANCELLED");
        assertThat(nets(alice, groupId)).containsExactly("0.00", "0.00", "0.00");
    }

    @Test
    void businessCompensationIsConfirmedByTheOtherSide() throws Exception {
        long groupId = createGroup(alice, "Office", "BUSINESS_EXPENSES");
        long b = join(bob, createLink(alice, groupId));
        createClaim(bob, groupId, "1000");
        JsonNode claim = claimPosition(alice, groupId, b);
        long s1 = data(propose(alice, "p1", groupId, business(claim, b, "BUSINESS_TO_EMPLOYEE", "1000"))
                .andExpect(status().isCreated())).path("resourceId").longValue();
        respond(bob, "c1", groupId, s1, "confirm", 0, claim).andExpect(status().isOk());
        // The business overpaid by 100: the representative proposes the compensation, the employee confirms.
        long k1 = data(compensate(alice, "k1", groupId, s1, 0, "100").andExpect(status().isCreated()))
                .path("resourceId").longValue();
        compensationRespond(alice, "x", groupId, k1, "confirm", 0, 0).andExpect(status().isConflict());
        compensationRespond(bob, "c", groupId, k1, "confirm", 0, 0).andExpect(status().isOk());
        JsonNode balances = balances(alice, groupId);
        assertThat(balances.path("business").path("totalLiability").decimalValue()).isEqualByComparingTo("100.00");
        assertThat(businessSum(balances)).isEqualByComparingTo("0");
        JsonNode comp = compensation(bob, groupId, k1);
        assertThat(comp.path("proposer").path("representedParty").stringValue()).isEqualTo("BUSINESS");
        assertThat(comp.path("originalReceiptId").longValue())
                .isEqualTo(settlement(bob, groupId, s1).path("receipt").path("id").longValue());
        assertThat(comp.path("confirmedPositionRevision").isNumber()).isTrue();
    }

    // ---------------------------------------------------------------- helpers

    private static Map<String, Object> shared(JsonNode position, long debtor, long creditor, String amount) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("positionId", position.path("positionId").longValue());
        body.put("expectedPositionRevision", position.path("revision").longValue());
        body.put("debtorMembershipId", debtor);
        body.put("creditorMembershipId", creditor);
        body.put("amount", new BigDecimal(amount));
        body.put("transactionDate", "2026-01-11");
        body.put("description", "UPI");
        return body;
    }

    private static Map<String, Object> business(JsonNode position, long employee, String direction, String amount) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("positionId", position.path("positionId").longValue());
        body.put("expectedPositionRevision", position.path("revision").longValue());
        body.put("employeeMembershipId", employee);
        body.put("direction", direction);
        body.put("amount", new BigDecimal(amount));
        body.put("transactionDate", "2026-01-11");
        return body;
    }

    private ResultActions propose(Actor actor, String key, long groupId, Object body) throws Exception {
        return send(post(GROUPS + "/" + groupId + "/settlements"), actor, key, body);
    }

    private ResultActions respond(Actor actor, String key, long groupId, long id, String action, long revision,
                                  JsonNode position) throws Exception {
        return respond(actor, key, groupId, id, action, revision, position.path("revision").longValue());
    }

    private ResultActions respond(Actor actor, String key, long groupId, long id, String action, long revision,
                                  long positionRevision) throws Exception {
        return send(post(GROUPS + "/" + groupId + "/settlements/" + id + "/" + action), actor, key,
                Map.of("expectedRevision", revision, "expectedPositionRevision", positionRevision));
    }

    private ResultActions compensate(Actor actor, String key, long groupId, long settlementId, long receiptRevision,
                                     String amount) throws Exception {
        return send(post(GROUPS + "/" + groupId + "/settlements/" + settlementId + "/compensations"), actor, key,
                Map.of("expectedReceiptRevision", receiptRevision, "amount", new BigDecimal(amount),
                        "transactionDate", "2026-01-12", "reason", "Recorded twice"));
    }

    private ResultActions compensationRespond(Actor actor, String key, long groupId, long id, String action,
                                              long revision, long receiptRevision) throws Exception {
        return send(post(GROUPS + "/" + groupId + "/settlement-compensations/" + id + "/" + action), actor, key,
                Map.of("expectedRevision", revision, "expectedReceiptRevision", receiptRevision));
    }

    private JsonNode settlement(Actor actor, long groupId, long id) throws Exception {
        return data(mvc.perform(get(GROUPS + "/" + groupId + "/settlements/" + id)
                .header("Authorization", actor.bearer())).andExpect(status().isOk()));
    }

    private JsonNode compensation(Actor actor, long groupId, long id) throws Exception {
        return data(mvc.perform(get(GROUPS + "/" + groupId + "/settlement-compensations/" + id)
                .header("Authorization", actor.bearer())).andExpect(status().isOk()));
    }

    /** The shared position between two members, read from the positions API. */
    private JsonNode position(Actor actor, long groupId, long x, long y) throws Exception {
        JsonNode items = data(mvc.perform(get(GROUPS + "/" + groupId + "/positions?membershipId=" + x)
                .header("Authorization", actor.bearer())).andExpect(status().isOk())).path("items");
        for (JsonNode item : items) {
            List<Long> parties = ids(item.path("parties"), "membershipId");
            if (parties.contains(x) && parties.contains(y)) return item;
        }
        throw new AssertionError("No position between " + x + " and " + y);
    }

    private JsonNode claimPosition(Actor actor, long groupId, long employee) throws Exception {
        JsonNode items = data(mvc.perform(get(GROUPS + "/" + groupId + "/positions?membershipId=" + employee)
                .header("Authorization", actor.bearer())).andExpect(status().isOk())).path("items");
        for (JsonNode item : items)
            if ("BUSINESS_CLAIM".equals(item.path("kind").stringValue())) return item;
        throw new AssertionError("No claim position for " + employee);
    }

    private long createShared(Actor payer, long groupId, String amount, long... members) throws Exception {
        List<Map<String, Object>> participants = new ArrayList<>();
        for (long member : members) participants.add(Map.of("membershipId", member));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("expectedGroupRevision", groupRevision(groupId));
        body.put("amount", new BigDecimal(amount));
        body.put("transactionDate", "2026-01-10");
        body.put("description", "Dinner");
        body.put("split", Map.of("method", "EQUAL", "participants", participants));
        return data(send(post(GROUPS + "/" + groupId + "/expenses"), payer, "e-" + UUID.randomUUID(), body)
                .andExpect(status().isCreated())).path("resourceId").longValue();
    }

    private long createExact(Actor payer, long groupId, String amount, Map<Long, String> shares) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("expectedGroupRevision", groupRevision(groupId));
        body.putAll(exactReplacement(amount, shares));
        return data(send(post(GROUPS + "/" + groupId + "/expenses"), payer, "e-" + UUID.randomUUID(), body)
                .andExpect(status().isCreated())).path("resourceId").longValue();
    }

    private static Map<String, Object> exactReplacement(String amount, Map<Long, String> shares) {
        List<Map<String, Object>> participants = new ArrayList<>();
        shares.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> participants.add(
                Map.of("membershipId", e.getKey(), "amount", new BigDecimal(e.getValue()))));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("amount", new BigDecimal(amount));
        body.put("transactionDate", "2026-01-10");
        body.put("description", "Dinner");
        body.put("split", Map.of("method", "EXACT", "participants", participants));
        return body;
    }

    private ResultActions correct(Actor author, String key, long groupId, long expenseId, long revision,
                                  Map<String, Object> replacement) throws Exception {
        return send(post(GROUPS + "/" + groupId + "/expenses/" + expenseId + "/corrections"), author, key, Map.of(
                "expectedGroupRevision", groupRevision(groupId), "expectedRevision", revision,
                "reason", "Fixed the bill", "replacement", replacement));
    }

    private void createClaim(Actor claimant, long groupId, String amount) throws Exception {
        send(post(GROUPS + "/" + groupId + "/expenses"), claimant, "b-" + UUID.randomUUID(), Map.of(
                "expectedGroupRevision", groupRevision(groupId), "amount", new BigDecimal(amount),
                "transactionDate", "2026-01-10", "description", "Taxi")).andExpect(status().isCreated());
    }

    private ResultActions archive(Actor owner, long groupId) throws Exception {
        return send(post(GROUPS + "/" + groupId + "/archive"), owner, null,
                Map.of("expectedRevision", groupRevision(groupId)));
    }

    private void makeAdmin(Actor owner, long groupId, long membershipId) throws Exception {
        role(owner, groupId, membershipId, "ADMIN");
    }

    private void demote(Actor owner, long groupId, long membershipId) throws Exception {
        role(owner, groupId, membershipId, "MEMBER");
    }

    private void role(Actor owner, long groupId, long membershipId, String role) throws Exception {
        send(post(GROUPS + "/" + groupId + "/members/" + membershipId + "/role"), owner, null, Map.of(
                "expectedGroupRevision", groupRevision(groupId), "expectedMemberRevision", memberRevision(membershipId),
                "role", role)).andExpect(status().isOk());
    }

    private ResultActions send(MockHttpServletRequestBuilder request, Actor actor, String key, Object body)
            throws Exception {
        request.header("Authorization", actor.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(body));
        if (key != null) request.header("Idempotency-Key", key);
        return mvc.perform(request);
    }

    private JsonNode balances(Actor actor, long groupId) throws Exception {
        return data(mvc.perform(get(GROUPS + "/" + groupId + "/balances").header("Authorization", actor.bearer()))
                .andExpect(status().isOk()));
    }

    private List<String> nets(Actor actor, long groupId) throws Exception {
        return decimals(balances(actor, groupId).path("members").path("items"), "netOutstanding");
    }

    private static BigDecimal sum(JsonNode balances) {
        BigDecimal sum = BigDecimal.ZERO;
        for (JsonNode row : balances.path("members").path("items"))
            sum = sum.add(row.path("netOutstanding").decimalValue());
        return sum;
    }

    private static BigDecimal businessSum(JsonNode balances) {
        return sum(balances).add(balances.path("business").path("netOutstanding").decimalValue());
    }

    private Actor actor(String username) throws Exception {
        User user = GroupIdentityTestSupport.createUser(users, passwords, "+91987654%04d".formatted(phone++));
        Actor actor = new Actor(user, "Bearer " + jwt.createAccessToken(user.getId()));
        mvc.perform(post("/api/v1/users/me/group-identity").header("Authorization", actor.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("username", username))))
                .andExpect(status().isCreated());
        return actor;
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

    private static List<String> states(JsonNode items) {
        List<String> values = new ArrayList<>();
        items.forEach(item -> values.add(item.has("toState") ? item.path("toState").stringValue()
                : item.path("state").stringValue()));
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
