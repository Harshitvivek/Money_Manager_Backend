package com.moneymanager.group;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moneymanager.group.service.GroupPositionChangeListener;
import com.moneymanager.group.repository.GroupFinancialEventRepository;
import com.moneymanager.group.service.GroupPositionChangeListener.PositionChange;
import com.moneymanager.group.service.PendingSettlementProposalInvalidator;
import com.moneymanager.group.service.PendingSettlementProposalInvalidator.PositionInvalidation;
import com.moneymanager.group.service.SettlementProposalInvalidationListener;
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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {"app.groups.lookup-max-requests=200", "app.groups.invite-link-max-requests=200",
        "app.features.group-personal-projection=false"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GroupExpenseCorrectionTests {
    static final String GROUPS = "/api/v1/groups";
    static final List<PositionInvalidation> CHANGES = new CopyOnWriteArrayList<>();
    static final AtomicBoolean FAIL_INVALIDATION = new AtomicBoolean();
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwords;
    @Autowired private JwtService jwt;
    @MockitoSpyBean private GroupFinancialEventRepository eventRepository;
    @Autowired private List<GroupPositionChangeListener> positionListeners;
    @Autowired private SettlementProposalInvalidationListener settlementHook;
    @Autowired private PlatformTransactionManager transactions;
    private int phone = 0;
    private Actor alice;
    private Actor bob;
    private Actor carol;
    private Actor dave;

    record Actor(User user, String bearer) {}

    /**
     * Stands in for the Chunk 14 settlement store behind the production {@link SettlementProposalInvalidationListener},
     * so every test exercises the registered hook end to end.
     */
    @TestConfiguration
    static class CapturingInvalidator {
        @Bean
        PendingSettlementProposalInvalidator capturingProposalInvalidator() {
            return invalidation -> {
                if (FAIL_INVALIDATION.get()) throw new IllegalStateException("simulated settlement store failure");
                CHANGES.add(invalidation);
                return 0;
            };
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        GroupIdentityTestSupport.clean(jdbc);
        CHANGES.clear();
        FAIL_INVALIDATION.set(false);
        alice = actor("alice");
        bob = actor("bob");
        carol = actor("carol");
        dave = actor("dave");
    }

    @AfterEach
    void cleanUp() {
        GroupIdentityTestSupport.clean(jdbc);
    }

    // ---------------------------------------------------------------- shared corrections

    @Test
    void onlyTheActiveAuthorCorrectsAndAdjustmentsReconcileForIncreaseAndDecrease() throws Exception {
        long groupId = createGroup(alice, "Trip", "SHARED_EXPENSES");
        String code = createLink(alice, groupId);
        long a = myMembership(alice, groupId);
        long b = join(bob, code);
        long c = join(carol, code);
        makeAdmin(alice, groupId, c);
        Map<String, Long> personal = personalCounts();
        long id = expenseId(create(bob, "e", groupId, equal(groupRevision(groupId), "900", a, b, c)));

        // The owner, an admin and another member are all denied; nothing is written.
        Map<String, Object> increase = correction(groupId, 0, exact("1200", Map.of(a, "500", b, "100", c, "600")));
        for (Actor other : List.of(alice, carol)) {
            correct(other, "x-" + other.user().getId(), groupId, id, increase).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode").value("GROUP_PERMISSION_DENIED"));
            send(post(path(groupId, id) + "/corrections/preview"), other, null, increase)
                    .andExpect(status().isForbidden());
            reverse(other, "r-" + other.user().getId(), groupId, id, reversal(groupId, 0))
                    .andExpect(status().isForbidden());
        }
        assertThat(count("group_expense_revisions")).isEqualTo(1);

        // The author's preview shows before/after and the per-pair adjustments, and writes nothing.
        JsonNode preview = data(send(post(path(groupId, id) + "/corrections/preview"), bob, null, increase)
                .andExpect(status().isOk()));
        assertThat(preview.path("changeKind").stringValue()).isEqualTo("CORRECTED");
        assertThat(preview.path("before").path("amount").decimalValue()).isEqualByComparingTo("900.00");
        assertThat(preview.path("after").path("amount").decimalValue()).isEqualByComparingTo("1200.00");
        assertThat(decimals(preview.path("after").path("allocations"), "amount"))
                .containsExactly("500.00", "100.00", "600.00");
        assertThat(decimals(preview.path("adjustments"), "amount")).containsExactly("200.00", "300.00");
        assertThat(preview.path("adjustments").get(0).path("debtor").path("membershipId").longValue()).isEqualTo(a);
        assertThat(preview.path("positions").get(1).path("before").path("amount").decimalValue())
                .isEqualByComparingTo("300.00");
        assertThat(preview.path("positions").get(1).path("after").path("amount").decimalValue())
                .isEqualByComparingTo("600.00");
        assertThat(count("group_expense_revisions")).isEqualTo(1);
        assertThat(count("group_financial_events")).isEqualTo(2);

        JsonNode ack = data(correct(bob, "c1", groupId, id, increase).andExpect(status().isOk()));
        assertThat(ack.path("resourceId").longValue()).isEqualTo(id);
        assertThat(ack.path("revision").longValue()).isEqualTo(1);
        JsonNode balances = balances(alice, groupId);
        assertThat(decimals(balances.path("members").path("items"), "netOutstanding"))
                .containsExactly("-500.00", "1100.00", "-600.00");
        assertThat(balances.path("totalExpense").decimalValue()).isEqualByComparingTo("1200.00");
        assertThat(decimals(balances.path("members").path("items"), "lifetimePaid"))
                .containsExactly("0.00", "1200.00", "0.00");
        assertThat(decimals(balances.path("members").path("items"), "lifetimeShare"))
                .containsExactly("500.00", "100.00", "600.00");
        assertThat(jdbc.queryForList("SELECT event_type FROM group_financial_events WHERE expense_revision = 1",
                String.class)).containsOnly("SHARE_ADJUSTMENT").hasSize(2);

        // Stale expected revision and an unchanged replacement are rejected.
        correct(bob, "stale", groupId, id, increase).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("REVISION_CONFLICT"));
        correct(bob, "same", groupId, id, correction(groupId, 1, exact("1200", Map.of(a, "500", b, "100", c, "600"))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.replacement").exists());

        // Decrease and drop Carol: the reverse-direction adjustment cancels what she owed.
        correct(bob, "c2", groupId, id, correction(groupId, 1, equal("300", a, b))).andExpect(status().isOk());
        balances = balances(alice, groupId);
        assertThat(decimals(balances.path("members").path("items"), "netOutstanding"))
                .containsExactly("-150.00", "150.00", "0.00");
        assertThat(sum(balances)).isEqualByComparingTo("0");
        assertThat(balances.path("totalExpense").decimalValue()).isEqualByComparingTo("300.00");
        Map<String, Object> drop = jdbc.queryForMap("SELECT debtor_membership_id, creditor_membership_id, amount"
                + " FROM group_financial_events WHERE expense_revision = 2 AND (debtor_membership_id = ?"
                + " OR creditor_membership_id = ?)", c, c);
        assertThat(((Number) drop.get("debtor_membership_id")).longValue()).isEqualTo(b);
        assertThat(((Number) drop.get("creditor_membership_id")).longValue()).isEqualTo(c);
        assertThat((BigDecimal) drop.get("amount")).isEqualByComparingTo("600.00");

        // History is append-only and readable newest first with actor and reason.
        assertThat(count("group_expense_allocations")).isEqualTo(3 + 3 + 2);
        JsonNode history = data(mvc.perform(get(path(groupId, id) + "/revisions").header("Authorization", alice.bearer()))
                .andExpect(status().isOk()));
        assertThat(ids(history.path("items"), "revision")).containsExactly(2L, 1L, 0L);
        JsonNode latest = history.path("items").get(0);
        assertThat(latest.path("changeKind").stringValue()).isEqualTo("CORRECTED");
        assertThat(latest.path("reason").stringValue()).isEqualTo("Fixed the bill");
        assertThat(latest.path("actorMembershipId").longValue()).isEqualTo(b);
        assertThat(latest.path("version").path("amount").decimalValue()).isEqualByComparingTo("300.00");
        assertThat(latest.path("obligationChanges").size()).isEqualTo(2);
        assertThat(history.path("items").get(2).path("reason").isNull()).isTrue();
        assertThat(history.path("items").get(2).path("obligationChanges").get(0).path("eventType").stringValue())
                .isEqualTo("EXPENSE_SHARE");

        // The registered settlement hook saw every change with its sorted affected positions and advanced revisions.
        assertThat(CHANGES).extracting(PositionInvalidation::cause).containsExactly("CREATED", "CORRECTED", "CORRECTED");
        assertThat(CHANGES.get(1).positionIds()).hasSize(2).isSorted();
        for (Map.Entry<Long, Long> entry : CHANGES.get(2).positionRevisions().entrySet())
            assertThat(jdbc.queryForObject("SELECT revision FROM group_positions WHERE id = ?", Long.class,
                    entry.getKey())).isEqualTo(entry.getValue());
        assertThat(personalCounts()).isEqualTo(personal);
    }

    @Test
    void correctionAfterOffsettingActivityCreatesALegitimateCreditInsteadOfClamping() throws Exception {
        long groupId = createGroup(alice, "Flat", "SHARED_EXPENSES");
        long a = myMembership(alice, groupId);
        long b = join(bob, createLink(alice, groupId));
        long id = expenseId(create(bob, "rent", groupId, exact(groupRevision(groupId), "600", Map.of(a, "600"))));
        // Alice's own expense brings the pair to zero, standing in for a confirmed repayment.
        create(alice, "back", groupId, exact(groupRevision(groupId), "600", Map.of(b, "600"))).andExpect(status().isCreated());
        assertThat(decimals(balances(bob, groupId).path("members").path("items"), "netOutstanding"))
                .containsOnly("0.00");

        JsonNode preview = data(send(post(path(groupId, id) + "/corrections/preview"), bob, null,
                correction(groupId, 0, exact("400", Map.of(a, "400")))).andExpect(status().isOk()));
        JsonNode effect = preview.path("positions").get(0);
        assertThat(effect.path("before").path("amount").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(effect.path("after").path("debtor").path("membershipId").longValue()).isEqualTo(b);
        assertThat(effect.path("after").path("creditor").path("membershipId").longValue()).isEqualTo(a);
        assertThat(effect.path("after").path("amount").decimalValue()).isEqualByComparingTo("200.00");

        correct(bob, "fix", groupId, id, correction(groupId, 0, exact("400", Map.of(a, "400")))).andExpect(status().isOk());
        assertThat(decimals(balances(alice, groupId).path("members").path("items"), "netOutstanding"))
                .containsExactly("200.00", "-200.00");
        JsonNode position = data(mvc.perform(get(GROUPS + "/" + groupId + "/positions").header("Authorization", alice.bearer())))
                .path("items").get(0);
        assertThat(position.path("debtor").path("membershipId").longValue()).isEqualTo(b);
        assertThat(position.path("amount").decimalValue()).isEqualByComparingTo("200.00");
        // Paid history is unchanged except for the corrected amount itself.
        assertThat(decimals(balances(alice, groupId).path("members").path("items"), "lifetimePaid"))
                .containsExactly("600.00", "400.00");
    }

    @Test
    void reversalIsAVisibleEventThatCancelsObligationsAndCannotRepeat() throws Exception {
        long groupId = createGroup(alice, "Trip", "SHARED_EXPENSES");
        String code = createLink(alice, groupId);
        long a = myMembership(alice, groupId);
        long b = join(bob, code);
        long c = join(carol, code);
        long keep = expenseId(create(alice, "keep", groupId, equal(groupRevision(groupId), "90", a, b, c)));
        long id = expenseId(create(bob, "e", groupId, equal(groupRevision(groupId), "100", a, b, c)));

        send(post(path(groupId, id) + "/reverse"), bob, "r", Map.of("expectedGroupRevision", groupRevision(groupId),
                "expectedRevision", 0)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.reason").exists());
        JsonNode preview = data(send(post(path(groupId, id) + "/reverse/preview"), bob, null,
                Map.of("expectedGroupRevision", groupRevision(groupId), "expectedRevision", 0)).andExpect(status().isOk()));
        assertThat(preview.path("changeKind").stringValue()).isEqualTo("REVERSED");
        assertThat(preview.path("after").isNull()).isTrue();
        assertThat(decimals(preview.path("adjustments"), "amount")).containsExactly("33.34", "33.33");

        reverse(bob, "r", groupId, id, reversal(groupId, 0)).andExpect(status().isOk());
        JsonNode expense = data(mvc.perform(get(path(groupId, id)).header("Authorization", carol.bearer())));
        assertThat(expense.path("status").stringValue()).isEqualTo("REVERSED");
        assertThat(expense.path("revision").longValue()).isEqualTo(1);
        assertThat(expense.path("amount").decimalValue()).isEqualByComparingTo("100.00");
        JsonNode balances = balances(alice, groupId);
        assertThat(balances.path("totalExpense").decimalValue()).isEqualByComparingTo("90.00");
        assertThat(decimals(balances.path("members").path("items"), "netOutstanding"))
                .containsExactly("60.00", "-30.00", "-30.00");
        assertThat(decimals(balances.path("members").path("items"), "lifetimePaid"))
                .containsExactly("90.00", "0.00", "0.00");
        JsonNode list = data(mvc.perform(get(GROUPS + "/" + groupId + "/expenses").header("Authorization", carol.bearer())));
        assertThat(list.path("totalElements").longValue()).isEqualTo(2);

        reverse(bob, "r2", groupId, id, reversal(groupId, 1)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("GROUP_EXPENSE_REVERSED"));
        correct(bob, "c", groupId, id, correction(groupId, 1, equal("50", a, b))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("GROUP_EXPENSE_REVERSED"));
        JsonNode history = data(mvc.perform(get(path(groupId, id) + "/revisions").header("Authorization", bob.bearer())));
        JsonNode reversed = history.path("items").get(0);
        assertThat(reversed.path("changeKind").stringValue()).isEqualTo("REVERSED");
        assertThat(reversed.path("status").stringValue()).isEqualTo("REVERSED");
        assertThat(reversed.path("version").path("allocations").size()).isEqualTo(3);
        assertThat(reversed.path("obligationChanges").size()).isEqualTo(2);
        assertThat(data(mvc.perform(get(path(groupId, keep)).header("Authorization", bob.bearer())))
                .path("status").stringValue()).isEqualTo("POSTED");
    }

    @Test
    void exactRetryReplaysChangedPayloadConflictsAndConcurrentEditorsSerialize() throws Exception {
        long groupId = createGroup(alice, "Trip", "SHARED_EXPENSES");
        long a = myMembership(alice, groupId);
        long b = join(bob, createLink(alice, groupId));
        long id = expenseId(create(bob, "e", groupId, equal(groupRevision(groupId), "100", a, b)));

        Map<String, Object> body = correction(groupId, 0, equal("120", a, b));
        send(post(path(groupId, id) + "/corrections"), bob, null, body).andExpect(status().isBadRequest());
        String first = correct(bob, "k", groupId, id, body).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(correct(bob, "k", groupId, id, body).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).isEqualTo(first);
        correct(bob, "k", groupId, id, correction(groupId, 0, equal("121", a, b))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_PAYLOAD_MISMATCH"));
        reverse(bob, "k", groupId, id, reversal(groupId, 0)).andExpect(status().isConflict());
        assertThat(count("group_expense_revisions")).isEqualTo(2);

        // Two tabs editing revision 1: exactly one wins, the other gets a revision conflict.
        List<Integer> statuses = race(List.of(
                () -> correct(bob, "tab-1", groupId, id, correction(groupId, 1, equal("150", a, b)))
                        .andReturn().getResponse().getStatus(),
                () -> correct(bob, "tab-2", groupId, id, correction(groupId, 1, equal("160", a, b)))
                        .andReturn().getResponse().getStatus(),
                () -> reverse(bob, "tab-3", groupId, id, reversal(groupId, 1)).andReturn().getResponse().getStatus()));
        assertThat(statuses).containsOnlyOnce(200).containsOnly(200, 409);
        assertThat(count("group_expense_revisions")).isEqualTo(3);
        JsonNode balances = balances(alice, groupId);
        assertThat(sum(balances)).isEqualByComparingTo("0");
        BigDecimal expected = jdbc.queryForObject("SELECT amount FROM group_expense_allocations WHERE expense_id = ?"
                + " AND revision = 2 AND membership_id = ?", BigDecimal.class, id, a);
        boolean reversed = "REVERSED".equals(jdbc.queryForObject("SELECT status FROM group_expenses WHERE id = ?",
                String.class, id));
        assertThat(balances.path("members").path("items").get(0).path("netOutstanding").decimalValue())
                .isEqualByComparingTo(reversed ? BigDecimal.ZERO : expected.negate());
    }

    // ---------------------------------------------------------------- lifecycle and visibility

    @Test
    void inactiveAuthorAndArchivedGroupCannotChangeExpenses() throws Exception {
        long groupId = createGroup(alice, "Trip", "SHARED_EXPENSES");
        String code = createLink(alice, groupId);
        long a = myMembership(alice, groupId);
        long b = join(bob, code);
        long c = join(carol, code);
        long bobs = expenseId(create(bob, "b", groupId, equal(groupRevision(groupId), "100", a, b)));
        long carols = expenseId(create(carol, "c", groupId, equal(groupRevision(groupId), "100", a, c)));

        send(post(GROUPS + "/" + groupId + "/leave"), bob, null, Map.of("expectedGroupRevision", groupRevision(groupId),
                "expectedMemberRevision", memberRevision(b))).andExpect(status().isOk());
        correct(bob, "left", groupId, bobs, correction(groupId, 0, equal("80", a, b))).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("GROUP_PERMISSION_DENIED"));
        reverse(bob, "left-r", groupId, bobs, reversal(groupId, 0)).andExpect(status().isForbidden());
        // The former author still reads their own expense's history.
        mvc.perform(get(path(groupId, bobs) + "/revisions").header("Authorization", bob.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].visibility").value("FULL"));

        send(post(GROUPS + "/" + groupId + "/archive"), alice, null, Map.of("expectedRevision", groupRevision(groupId)))
                .andExpect(status().isOk());
        correct(carol, "arch", groupId, carols, correction(groupId, 0, equal("80", a, c))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("GROUP_ARCHIVED"));
        reverse(carol, "arch-r", groupId, carols, reversal(groupId, 0)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("GROUP_ARCHIVED"));
        assertThat(count("group_expense_revisions")).isEqualTo(2);
    }

    @Test
    void formerParticipantKeepsHistoricalEffectAndOnlyHistoricalFormerMembersMayStay() throws Exception {
        long groupId = createGroup(alice, "Trip", "SHARED_EXPENSES");
        String code = createLink(alice, groupId);
        long a = myMembership(alice, groupId);
        long b = join(bob, code);
        long c = join(carol, code);
        long d = join(dave, code);
        long other = expenseId(create(alice, "other", groupId, equal(groupRevision(groupId), "40", a, b)));
        long id = expenseId(create(bob, "e", groupId, equal(groupRevision(groupId), "300", a, b, c)));
        for (long member : List.of(c, d))
            send(post(GROUPS + "/" + groupId + "/members/" + member + "/remove"), alice, null, Map.of(
                    "expectedGroupRevision", groupRevision(groupId), "expectedMemberRevision", memberRevision(member)))
                    .andExpect(status().isOk());

        // A removed member who was never part of the expense cannot be added; a historical one may be adjusted.
        correct(bob, "dave", groupId, id, correction(groupId, 0, equal("300", a, b, c, d))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("MEMBER_INACTIVE"));
        correct(bob, "up", groupId, id, correction(groupId, 0, equal("600", a, b, c))).andExpect(status().isOk());
        correct(bob, "drop", groupId, id, correction(groupId, 1, equal("600", a, b))).andExpect(status().isOk());

        JsonNode history = data(mvc.perform(get(path(groupId, id) + "/revisions").header("Authorization", carol.bearer()))
                .andExpect(status().isOk()));
        assertThat(ids(history.path("items"), "revision")).containsExactly(2L, 1L, 0L);
        JsonNode latest = history.path("items").get(0);
        assertThat(latest.path("visibility").stringValue()).isEqualTo("PERSONAL_SLICE");
        assertThat(latest.path("version").path("amount").isNull()).isTrue();
        assertThat(latest.path("version").path("allocations").size()).isZero();
        JsonNode reversed = latest.path("obligationChanges");
        assertThat(reversed.size()).isEqualTo(1);
        assertThat(reversed.get(0).path("creditor").path("membershipId").longValue()).isEqualTo(c);
        assertThat(reversed.get(0).path("amount").decimalValue()).isEqualByComparingTo("200.00");
        assertThat(decimals(history.path("items").get(1).path("version").path("allocations"), "amount"))
                .containsExactly("200.00");
        assertThat(decimals(history.path("items").get(2).path("obligationChanges"), "amount")).containsExactly("100.00");
        reset(eventRepository);
        for (int page = 0; page < 4; page++) {
            JsonNode revisionPage = data(mvc.perform(get(path(groupId, id) + "/revisions")
                    .header("Authorization", carol.bearer()).param("size", "1").param("page", String.valueOf(page)))
                    .andExpect(status().isOk()));
            assertThat(revisionPage.path("totalElements").longValue()).isEqualTo(3);
            assertThat(revisionPage.path("items").size()).isEqualTo(page < 3 ? 1 : 0);
            if (page < 3) {
                assertThat(revisionPage.path("items").get(0).path("revision").longValue()).isEqualTo(2L - page);
                assertThat(revisionPage.path("items").get(0).path("obligationChanges"))
                        .isEqualTo(history.path("items").get(page).path("obligationChanges"));
            }
        }
        verify(eventRepository, never()).findByExpenseIdOrderByIdAsc(anyLong());
        mvc.perform(get(path(groupId, other) + "/revisions").header("Authorization", carol.bearer()))
                .andExpect(status().isNotFound());
        mvc.perform(get(path(groupId, id) + "/revisions").header("Authorization", dave.bearer()))
                .andExpect(status().isNotFound());

        JsonNode own = data(mvc.perform(get(GROUPS + "/" + groupId + "/balances").header("Authorization", carol.bearer())))
                .path("members").path("items");
        assertThat(own.size()).isEqualTo(1);
        assertThat(own.get(0).path("netOutstanding").decimalValue()).isEqualByComparingTo("0.00");
        mvc.perform(get(GROUPS + "/" + groupId + "/positions").header("Authorization", carol.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.items[0].amount").value(0));
        mvc.perform(get(GROUPS + "/" + groupId + "/positions").header("Authorization", carol.bearer())
                .param("outstandingOnly", "true")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(0));
        mvc.perform(get(GROUPS + "/" + groupId + "/balances").header("Authorization", carol.bearer())
                .param("size", "1").param("page", "1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.members.totalElements").value(1))
                .andExpect(jsonPath("$.data.members.items.length()").value(0));
        assertThat(sum(balances(alice, groupId))).isEqualByComparingTo("0");
    }

    @Test
    void replacementValidationIsPrefixedAndSharedOnlyFieldsAreRejected() throws Exception {
        long groupId = createGroup(alice, "Trip", "SHARED_EXPENSES");
        long a = myMembership(alice, groupId);
        long b = join(bob, createLink(alice, groupId));
        long id = expenseId(create(bob, "e", groupId, equal(groupRevision(groupId), "100", a, b)));

        correct(bob, "neg", groupId, id, correction(groupId, 0, equal("-5", a, b))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors['replacement.amount']").exists());
        correct(bob, "pct", groupId, id, correction(groupId, 0, Map.of("amount", 100, "transactionDate", "2026-01-10",
                "description", "Dinner", "split", Map.of("method", "PERCENT", "participants", List.of(
                        Map.of("membershipId", a, "percentage", 50), Map.of("membershipId", b, "percentage", 49))))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors['replacement.split.participants']").exists());
        Map<String, Object> payer = new LinkedHashMap<>(equal("100", a));
        payer.put("payerMembershipId", a);
        correct(bob, "payer", groupId, id, correction(groupId, 0, payer)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors['replacement.payerMembershipId']").exists());
        Map<String, Object> noSplit = new LinkedHashMap<>(equal("100", a));
        noSplit.remove("split");
        correct(bob, "split", groupId, id, correction(groupId, 0, noSplit)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors['replacement.split']").exists());
        Map<String, Object> linked = correction(groupId, 0, equal("90", a, b));
        linked.put("myPersonalPosting", Map.of("accountId", 1));
        correct(bob, "link", groupId, id, linked).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("FEATURE_DISABLED"));
        Map<String, Object> longReason = correction(groupId, 0, equal("90", a, b));
        longReason.put("reason", "x".repeat(501));
        correct(bob, "long", groupId, id, longReason).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.reason").exists());
        correct(bob, "unknown", groupId, id, correction(groupId, 0, equal("90", a, 999_999L)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("GROUP_MEMBER_NOT_FOUND"));
        mvc.perform(get(path(groupId, id + 1_000) + "/revisions").header("Authorization", bob.bearer()))
                .andExpect(status().isNotFound());
        long foreign = createGroup(carol, "Elsewhere", "SHARED_EXPENSES");
        correct(bob, "foreign", foreign, id, correction(foreign, 0, equal("90", a, b))).andExpect(status().isNotFound());
        assertThat(count("group_expense_revisions")).isEqualTo(1);
    }

    // ---------------------------------------------------------------- business corrections

    @Test
    void businessClaimCorrectionAndReversalAdjustLiabilityOnly() throws Exception {
        long groupId = createGroup(alice, "Office", "BUSINESS_EXPENSES");
        long b = join(bob, createLink(alice, groupId));
        Map<String, Long> personal = personalCounts();
        long id = expenseId(create(bob, "claim", groupId, GroupBusinessExpenseTests.claim(groupRevision(groupId), "1000")));

        correct(alice, "owner", groupId, id, correction(groupId, 0, claim("600"))).andExpect(status().isForbidden());
        Map<String, Object> split = new LinkedHashMap<>(claim("600"));
        split.put("split", Map.of("method", "EQUAL", "participants", List.of(Map.of("membershipId", b))));
        correct(bob, "split", groupId, id, correction(groupId, 0, split)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors['replacement.split']").exists());
        Map<String, Object> claimant = new LinkedHashMap<>(claim("600"));
        claimant.put("claimantMembershipId", b);
        correct(bob, "claimant", groupId, id, correction(groupId, 0, claimant)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors['replacement.claimantMembershipId']").exists());

        JsonNode preview = data(send(post(path(groupId, id) + "/corrections/preview"), bob, null,
                correction(groupId, 0, claim("600"))).andExpect(status().isOk()));
        assertThat(preview.path("expenseKind").stringValue()).isEqualTo("BUSINESS");
        assertThat(preview.path("after").path("businessClaim").path("amount").decimalValue()).isEqualByComparingTo("600.00");
        assertThat(preview.path("adjustments").get(0).path("eventType").stringValue()).isEqualTo("CLAIM_ADJUSTMENT");
        assertThat(preview.path("adjustments").get(0).path("debtor").path("membershipId").longValue()).isEqualTo(b);
        assertThat(preview.path("positions").get(0).path("after").path("debtor").path("kind").stringValue())
                .isEqualTo("BUSINESS");
        assertThat(preview.path("positions").get(0).path("after").path("amount").decimalValue())
                .isEqualByComparingTo("600.00");

        correct(bob, "fix", groupId, id, correction(groupId, 0, claim("600"))).andExpect(status().isOk());
        JsonNode balances = balances(alice, groupId);
        assertThat(balances.path("business").path("totalLiability").decimalValue()).isEqualByComparingTo("600.00");
        assertThat(balances.path("totalExpense").decimalValue()).isEqualByComparingTo("600.00");
        assertThat(businessSum(balances)).isEqualByComparingTo("0");
        Map<String, Object> event = jdbc.queryForMap("SELECT event_type, debtor_membership_id, creditor_membership_id,"
                + " amount FROM group_financial_events WHERE expense_revision = 1");
        assertThat(event.get("event_type")).isEqualTo("CLAIM_ADJUSTMENT");
        assertThat(((Number) event.get("debtor_membership_id")).longValue()).isEqualTo(b);
        assertThat(event.get("creditor_membership_id")).isNull();
        assertThat((BigDecimal) event.get("amount")).isEqualByComparingTo("400.00");

        correct(bob, "up", groupId, id, correction(groupId, 1, claim("1500"))).andExpect(status().isOk());
        assertThat(balances(alice, groupId).path("business").path("totalLiability").decimalValue())
                .isEqualByComparingTo("1500.00");
        reverse(bob, "rev", groupId, id, reversal(groupId, 2)).andExpect(status().isOk());
        balances = balances(alice, groupId);
        assertThat(balances.path("business").path("totalLiability").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(balances.path("totalExpense").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(businessSum(balances)).isEqualByComparingTo("0");
        assertThat(count("group_expense_allocations")).isZero();
        assertThat(CHANGES).extracting(PositionInvalidation::cause)
                .containsExactly("CREATED", "CORRECTED", "CORRECTED", "REVERSED");
        assertThat(CHANGES).extracting(change -> change.positionIds().size()).containsOnly(1);
        assertThat(personalCounts()).isEqualTo(personal);
    }

    // ---------------------------------------------------------------- settlement integration hook

    @Test
    void settlementHookIsRegisteredAndItsFailureRollsBackTheWholeChange() throws Exception {
        assertThat(positionListeners).contains(settlementHook);
        long groupId = createGroup(alice, "Trip", "SHARED_EXPENSES");
        long a = myMembership(alice, groupId);
        long b = join(bob, createLink(alice, groupId));
        long id = expenseId(create(bob, "e", groupId, equal(groupRevision(groupId), "100", a, b)));
        long position = jdbc.queryForObject("SELECT id FROM group_positions WHERE group_id = ?", Long.class, groupId);
        long positionRevision = jdbc.queryForObject("SELECT revision FROM group_positions WHERE id = ?", Long.class,
                position);
        int revisionsBefore = count("group_expense_revisions");
        int eventsBefore = count("group_financial_events");
        int allocationsBefore = count("group_expense_allocations");
        CHANGES.clear();

        // If pending proposals cannot be invalidated, the correction must not post at all.
        FAIL_INVALIDATION.set(true);
        Map<String, Object> body = correction(groupId, 0, equal("160", a, b));
        correct(bob, "k", groupId, id, body).andExpect(status().is5xxServerError());
        reverse(bob, "r", groupId, id, reversal(groupId, 0)).andExpect(status().is5xxServerError());
        assertThat(count("group_expense_revisions")).isEqualTo(revisionsBefore);
        assertThat(count("group_financial_events")).isEqualTo(eventsBefore);
        assertThat(count("group_expense_allocations")).isEqualTo(allocationsBefore);
        assertThat(jdbc.queryForObject("SELECT revision FROM group_expenses WHERE id = ?", Long.class, id)).isZero();
        assertThat(jdbc.queryForObject("SELECT revision FROM group_positions WHERE id = ?", Long.class, position))
                .isEqualTo(positionRevision);
        assertThat(CHANGES).isEmpty();

        // Nothing about the failed attempt was stored, so the same key and body post once the store recovers.
        FAIL_INVALIDATION.set(false);
        correct(bob, "k", groupId, id, body).andExpect(status().isOk());
        assertThat(CHANGES).singleElement().satisfies(change -> {
            assertThat(change.groupId()).isEqualTo(groupId);
            assertThat(change.expenseId()).isEqualTo(id);
            assertThat(change.expenseRevision()).isEqualTo(1);
            assertThat(change.cause()).isEqualTo("CORRECTED");
            assertThat(change.positionRevisions()).containsExactly(Map.entry(position, positionRevision + 1));
        });
        assertThat(count("group_expense_revisions")).isEqualTo(revisionsBefore + 1);
    }

    @Test
    void settlementHookRefusesToRunOutsideTheWriteOrForAnotherGroupsPositions() throws Exception {
        long groupId = createGroup(alice, "Trip", "SHARED_EXPENSES");
        long a = myMembership(alice, groupId);
        long b = join(bob, createLink(alice, groupId));
        long id = expenseId(create(bob, "e", groupId, equal(groupRevision(groupId), "100", a, b)));
        long position = jdbc.queryForObject("SELECT id FROM group_positions WHERE group_id = ?", Long.class, groupId);
        long otherGroup = createGroup(alice, "Other", "SHARED_EXPENSES");
        CHANGES.clear();

        PositionChange outside = new PositionChange(groupId, id, 1, "CORRECTED", List.of(position));
        assertThatThrownBy(() -> settlementHook.onPositionsChanged(outside)).isInstanceOf(IllegalStateException.class);
        TransactionTemplate tx = new TransactionTemplate(transactions);
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> settlementHook.onPositionsChanged(
                new PositionChange(otherGroup, id, 1, "CORRECTED", List.of(position)))))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> settlementHook.onPositionsChanged(
                new PositionChange(groupId, id, 1, "CORRECTED", List.of(Long.MAX_VALUE)))))
                .isInstanceOf(IllegalStateException.class);
        assertThat(CHANGES).isEmpty();
        tx.executeWithoutResult(status -> settlementHook.onPositionsChanged(outside));
        assertThat(CHANGES).singleElement().extracting(PositionInvalidation::positionIds).isEqualTo(List.of(position));
    }

    // ---------------------------------------------------------------- helpers

    private Map<String, Object> correction(long groupId, long expectedRevision, Map<String, Object> replacement) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("expectedGroupRevision", groupRevision(groupId));
        body.put("expectedRevision", expectedRevision);
        body.put("reason", "Fixed the bill");
        body.put("replacement", replacement);
        return body;
    }

    private Map<String, Object> reversal(long groupId, long expectedRevision) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("expectedGroupRevision", groupRevision(groupId));
        body.put("expectedRevision", expectedRevision);
        body.put("reason", "Posted by mistake");
        return body;
    }

    private static Map<String, Object> equal(String amount, long... members) {
        List<Map<String, Object>> participants = new ArrayList<>();
        for (long member : members) participants.add(Map.of("membershipId", member));
        return replacement(amount, Map.of("method", "EQUAL", "participants", participants));
    }

    private static Map<String, Object> exact(String amount, Map<Long, String> shares) {
        List<Map<String, Object>> participants = new ArrayList<>();
        shares.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> participants.add(
                Map.of("membershipId", e.getKey(), "amount", new BigDecimal(e.getValue()))));
        return replacement(amount, Map.of("method", "EXACT", "participants", participants));
    }

    private static Map<String, Object> claim(String amount) {
        return replacement(amount, null);
    }

    private static Map<String, Object> replacement(String amount, Map<String, Object> split) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("amount", new BigDecimal(amount));
        body.put("transactionDate", "2026-01-10");
        body.put("description", "Dinner");
        if (split != null) body.put("split", split);
        return body;
    }

    /** A creation body: the replacement fields plus the group revision. */
    private static Map<String, Object> equal(long groupRevision, String amount, long... members) {
        return withRevision(groupRevision, equal(amount, members));
    }

    private static Map<String, Object> exact(long groupRevision, String amount, Map<Long, String> shares) {
        return withRevision(groupRevision, exact(amount, shares));
    }

    private static Map<String, Object> withRevision(long groupRevision, Map<String, Object> fields) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("expectedGroupRevision", groupRevision);
        body.putAll(fields);
        return body;
    }

    private static String path(long groupId, long expenseId) {
        return GROUPS + "/" + groupId + "/expenses/" + expenseId;
    }

    private ResultActions create(Actor actor, String key, long groupId, Object body) throws Exception {
        return send(post(GROUPS + "/" + groupId + "/expenses"), actor, key, body).andExpect(status().isCreated());
    }

    private long expenseId(ResultActions created) throws Exception {
        return data(created).path("resourceId").longValue();
    }

    private ResultActions correct(Actor actor, String key, long groupId, long expenseId, Object body) throws Exception {
        return send(post(path(groupId, expenseId) + "/corrections"), actor, key, body);
    }

    private ResultActions reverse(Actor actor, String key, long groupId, long expenseId, Object body) throws Exception {
        return send(post(path(groupId, expenseId) + "/reverse"), actor, key, body);
    }

    private ResultActions send(MockHttpServletRequestBuilder request, Actor actor, String key, Object body) throws Exception {
        request.header("Authorization", actor.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(body));
        if (key != null) request.header("Idempotency-Key", key);
        return mvc.perform(request);
    }

    private void makeAdmin(Actor owner, long groupId, long membershipId) throws Exception {
        send(post(GROUPS + "/" + groupId + "/members/" + membershipId + "/role"), owner, null, Map.of(
                "expectedGroupRevision", groupRevision(groupId), "expectedMemberRevision", memberRevision(membershipId),
                "role", "ADMIN")).andExpect(status().isOk());
    }

    private JsonNode balances(Actor actor, long groupId) throws Exception {
        return data(mvc.perform(get(GROUPS + "/" + groupId + "/balances").header("Authorization", actor.bearer()))
                .andExpect(status().isOk()));
    }

    private static BigDecimal sum(JsonNode balances) {
        BigDecimal sum = BigDecimal.ZERO;
        for (JsonNode row : balances.path("members").path("items")) sum = sum.add(row.path("netOutstanding").decimalValue());
        return sum;
    }

    private static BigDecimal businessSum(JsonNode balances) {
        return sum(balances).add(balances.path("business").path("netOutstanding").decimalValue());
    }

    private Actor actor(String username) throws Exception {
        User user = GroupIdentityTestSupport.createUser(users, passwords, "+91987653%04d".formatted(phone++));
        Actor actor = new Actor(user, "Bearer " + jwt.createAccessToken(user.getId()));
        mvc.perform(post("/api/v1/users/me/group-identity").header("Authorization", actor.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of("username", username))))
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
