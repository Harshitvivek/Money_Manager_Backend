package com.moneymanager.personal;

import static com.moneymanager.personal.PersonalOperationTests.OPERATIONS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moneymanager.personal.entity.DebtEventKind;
import com.moneymanager.personal.repository.PersonalDebtEventRepository;
import com.moneymanager.security.JwtService;
import com.moneymanager.user.repository.UserRepository;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PersonalDebtTests {
    private static final String DEBTS = "/api/v1/personal-debts";
    private static final String CONTRACT = "X-Financial-Contract";
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwords;
    @Autowired private JwtService jwt;
    @MockitoSpyBean private PersonalDebtEventRepository debtEvents;
    private String bearer;
    private String otherBearer;

    @BeforeEach
    void setUp() {
        PersonalOperationTests.clean(jdbc);
        jdbc.update("DELETE FROM refresh_tokens");
        jdbc.update("DELETE FROM pending_registrations");
        jdbc.update("DELETE FROM otp_verifications");
        jdbc.update("DELETE FROM users");
        bearer = "Bearer " + jwt.createAccessToken(PersonalOperationTests.createUser(users, passwords, "+919876543210").getId());
        otherBearer = "Bearer " + jwt.createAccessToken(PersonalOperationTests.createUser(users, passwords, "+919876543211").getId());
    }

    @AfterEach
    void cleanUp() {
        reset(debtEvents);
        PersonalOperationTests.clean(jdbc);
    }

    @Test
    void friendPaysMyThousandThenIRepayThreeHundredAndSevenHundred() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "2000");
        long friend = account(bearer, "Rahul", "PERSON", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        JsonNode operation = data(create("op", PersonalOperationTests.otherPaid("1000.00", friend, food)).andExpect(status().isCreated()));
        String debtRef = operation.path("debts").get(0).path("debtRef").asText();
        assertThat(debtRef).matches("origin:[1-9][0-9]*");

        JsonNode first = data(pay(bearer, "pay-300", debtRef, payment(0, "300.00", bank, "2026-12-01")).andExpect(status().isCreated()));
        assertThat(first.path("direction").asText()).isEqualTo("MADE");
        assertThat(first.path("amount").decimalValue()).isEqualByComparingTo("300.00");
        assertThat(first.path("positionRevision").asInt()).isEqualTo(1);
        assertThat(first.path("debt").path("signedOutstanding").decimalValue()).isEqualByComparingTo("-700.00");
        assertThat(first.path("debt").path("amount").decimalValue()).isEqualByComparingTo("1000.00");
        assertBalance(bank, "1700");
        assertBalance(friend, "-700");
        mvc.perform(get(DEBTS + "/" + debtRef + "/summary").header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.signedOutstanding").value(-700.00))
                .andExpect(jsonPath("$.data.revision").value(1));
        mvc.perform(get(DEBTS + "/" + debtRef + "/summary").header("Authorization", otherBearer))
                .andExpect(status().isNotFound());
        mvc.perform(get(DEBTS + "/" + debtRef + "/history").header("Authorization", otherBearer))
                .andExpect(status().isNotFound());
        verify(debtEvents, never()).findForOrigin(anyLong(), anyLong());

        JsonNode second = data(pay(bearer, "pay-700", debtRef, payment(1, "700.00", bank, "2026-12-02")).andExpect(status().isCreated()));
        assertThat(second.path("debt").path("signedOutstanding").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(second.path("debt").path("direction").asText()).isEqualTo("SETTLED");
        assertBalance(bank, "1000");
        assertBalance(friend, "0");
        pay(bearer, "pay-more", debtRef, payment(2, "1.00", bank, "2026-12-03")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("REPAYMENT_EXCEEDS_OUTSTANDING"));

        mvc.perform(get(DEBTS + "/" + debtRef + "/history").header("Authorization", bearer).param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(3))
                .andExpect(jsonPath("$.data.totalPages").value(3))
                .andExpect(jsonPath("$.data.items[0].eventKind").value("ORIGIN"));
        mvc.perform(get(DEBTS + "/" + debtRef + "/history").header("Authorization", bearer).param("page", "1").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].paymentId").value(first.path("paymentId").asLong()));
        mvc.perform(get(DEBTS + "/" + debtRef + "/history").header("Authorization", bearer).param("page", "3").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items.length()").value(0));
        mvc.perform(get(DEBTS + "/" + debtRef + "/history").header("Authorization", bearer).param("size", "101"))
                .andExpect(status().isBadRequest());
        verify(debtEvents, never()).findForOrigin(anyLong(), anyLong());

        assertMonth("11", "1000.00", 1);
        assertMonth("12", "0", 0);
        mvc.perform(get(DEBTS + "/" + debtRef).header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.debt.revision").value(2))
                .andExpect(jsonPath("$.data.history.length()").value(3))
                .andExpect(jsonPath("$.data.history[0].eventKind").value("ORIGIN"))
                .andExpect(jsonPath("$.data.history[1].eventKind").value("PAYMENT"))
                .andExpect(jsonPath("$.data.history[1].signedAmount").value(300.00))
                .andExpect(jsonPath("$.data.history[1].paymentId").value(first.path("paymentId").asLong()))
                .andExpect(jsonPath("$.data.history[2].effectiveDate").value("2026-12-02"));
        mvc.perform(get(DEBTS).header("Authorization", bearer).param("status", "OPEN")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(0));
        mvc.perform(get(DEBTS).header("Authorization", bearer).param("status", "SETTLED")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].debtRef").value(debtRef));
        mvc.perform(get("/api/v1/transactions/" + first.path("transactionId").asLong()).header("Authorization", bearer)
                        .header(CONTRACT, "2")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.type").value("DEBT_PAYMENT"))
                .andExpect(jsonPath("$.data.ownExpenseAmount").value(0.00))
                .andExpect(jsonPath("$.data.components.length()").value(2))
                .andExpect(jsonPath("$.data.components[1].debtRef").value(debtRef));
        assertThat(count("financial_transactions WHERE type IN ('INCOME', 'EXPENSE')")).isZero();
    }

    @Test
    void mixedFourHundredSixHundredPaymentIsCollectedWithoutIncome() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "2000");
        long amit = account(bearer, "Amit", "PERSON", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        JsonNode operation = data(create("op", iPaid("1000.00", "400.00", bank, food, Map.of(amit, "600.00"), "2026-11-30"))
                .andExpect(status().isCreated()));
        String debtRef = operation.path("debts").get(0).path("debtRef").asText();
        assertBalance(bank, "1000");
        assertBalance(amit, "600");
        JsonNode paid = data(pay(bearer, "collect", debtRef, payment(0, "600.00", bank, "2026-11-30")).andExpect(status().isCreated()));
        assertThat(paid.path("direction").asText()).isEqualTo("RECEIVED");
        assertBalance(bank, "1600");
        assertBalance(amit, "0");
        assertMonth("11", "400.00", 1);
        mvc.perform(get("/api/v1/dashboard/summary").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalAvailableMoney").value(1600))
                .andExpect(jsonPath("$.data.totalReceivable").value(0));
    }

    @Test
    void correctionAfterFullSettlementCreatesCreditAndPreservesPayments() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "2000");
        long amit = account(bearer, "Amit", "PERSON", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        JsonNode operation = data(create("op", iPaid("1000.00", "400.00", bank, food, Map.of(amit, "600.00"), "2026-11-30"))
                .andExpect(status().isCreated()));
        long operationId = operation.path("operationId").asLong();
        String debtRef = operation.path("debts").get(0).path("debtRef").asText();
        pay(bearer, "collect", debtRef, payment(0, "600.00", bank, "2026-11-30")).andExpect(status().isCreated());
        assertBalance(bank, "1600");

        Map<String, Object> correction = change(0, "Amit only owed 400",
                iPaid("1000.00", "600.00", bank, food, Map.of(amit, "400.00"), "2026-11-30"));
        JsonNode corrected = data(correct(operationId, "fix", correction).andExpect(status().isOk()));
        assertThat(corrected.path("revision").asInt()).isEqualTo(1);
        assertThat(corrected.path("ownExpenseAmount").decimalValue()).isEqualByComparingTo("600.00");
        assertThat(corrected.path("debts").get(0).path("debtRef").asText()).isEqualTo(debtRef);
        assertThat(corrected.path("debts").get(0).path("signedOutstanding").decimalValue()).isEqualByComparingTo("-200.00");
        assertBalance(bank, "1600");
        assertBalance(amit, "-200");
        assertMonth("11", "600.00", 1);
        assertThat(count("personal_debt_payments")).isEqualTo(1);
        assertThat(count("personal_debt_events WHERE event_kind = 'CORRECTION_ADJUSTMENT' AND signed_amount = -200")).isEqualTo(1);

        String replay = correct(operationId, "fix", correction).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(mapper.readTree(replay).path("data").path("revision").asInt()).isEqualTo(1);
        correction.put("reason", "Different reason");
        correct(operationId, "fix", correction).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_PAYLOAD_MISMATCH"));
        correct(operationId, "stale", correction).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("REVISION_CONFLICT"));

        JsonNode debt = data(mvc.perform(get(DEBTS + "/" + debtRef).header("Authorization", bearer)).andExpect(status().isOk()));
        assertThat(debt.path("debt").path("direction").asText()).isEqualTo("PAYABLE");
        assertThat(debt.path("debt").path("amount").decimalValue()).isEqualByComparingTo("400.00");
        assertThat(debt.path("debt").path("sourceRevision").asInt()).isEqualTo(1);
        int revision = debt.path("debt").path("revision").asInt();
        pay(bearer, "refund", debtRef, payment(revision, "200.00", bank, "2026-12-01")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.direction").value("MADE"))
                .andExpect(jsonPath("$.data.debt.signedOutstanding").value(0.00));
        assertBalance(bank, "1400");
        assertBalance(amit, "0");
        mvc.perform(get(OPERATIONS + "/" + operationId + "/revisions").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[1].changeKind").value("CORRECTION"))
                .andExpect(jsonPath("$.data[1].reason").value("Amit only owed 400"))
                .andExpect(jsonPath("$.data[1].before.ownExpenseAmount").value(400.00))
                .andExpect(jsonPath("$.data[1].after.ownExpenseAmount").value(600.00));
    }

    @Test
    void reversalAfterSettlementLeavesRefundableCredit() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "2000");
        long friend = account(bearer, "Rahul", "PERSON", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        JsonNode operation = data(create("op", PersonalOperationTests.otherPaid("1000.00", friend, food)).andExpect(status().isCreated()));
        long operationId = operation.path("operationId").asLong();
        String debtRef = operation.path("debts").get(0).path("debtRef").asText();
        pay(bearer, "pay", debtRef, payment(0, "600.00", bank, "2026-12-01")).andExpect(status().isCreated());

        JsonNode reversed = data(reverse(operationId, "undo", change(0, "Duplicate entry", null)).andExpect(status().isOk()));
        assertThat(reversed.path("status").asText()).isEqualTo("REVERSED");
        assertThat(reversed.path("revision").asInt()).isEqualTo(1);
        assertThat(reversed.path("debts").get(0).path("signedOutstanding").decimalValue()).isEqualByComparingTo("600.00");
        assertBalance(friend, "600");
        assertBalance(bank, "1400");
        assertMonth("11", "0", 0);
        reverse(operationId, "undo-again", change(1, "Again", null)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("TRANSACTION_ALREADY_REVERSED"));
        correct(operationId, "after-reverse", change(1, "Fix", PersonalOperationTests.otherPaid("10", friend, food)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("TRANSACTION_ALREADY_REVERSED"));

        pay(bearer, "refund", debtRef, payment(2, "600.00", bank, "2026-12-05")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.direction").value("RECEIVED"));
        assertBalance(bank, "2000");
        assertBalance(friend, "0");
        assertThat(count("account_entries WHERE entry_kind = 'REVERSAL'")).isEqualTo(1);
    }

    @Test
    void concurrentOverpaymentPostsOnlyOnce() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "2000");
        long amit = account(bearer, "Amit", "PERSON", null, "0");
        JsonNode operation = data(create("op", iPaid("1000.00", "0.00", bank, null, Map.of(amit, "1000.00"), "2026-11-30"))
                .andExpect(status().isCreated()));
        String debtRef = operation.path("debts").get(0).path("debtRef").asText();
        List<MvcResult> results = concurrently(
                () -> pay(bearer, "first", debtRef, payment(0, "700.00", bank, "2026-12-01")).andReturn(),
                () -> pay(bearer, "second", debtRef, payment(0, "700.00", bank, "2026-12-01")).andReturn());
        assertThat(results).extracting(result -> result.getResponse().getStatus()).containsExactlyInAnyOrder(201, 409);
        assertThat(count("personal_debt_payments")).isEqualTo(1);
        assertBalance(amit, "300");

        List<MvcResult> retries = concurrently(
                () -> pay(bearer, "same", debtRef, payment(1, "300.00", bank, "2026-12-01")).andReturn(),
                () -> pay(bearer, "same", debtRef, payment(1, "300.00", bank, "2026-12-01")).andReturn());
        assertThat(retries).extracting(result -> result.getResponse().getStatus()).containsExactly(201, 201);
        assertThat(retries.get(0).getResponse().getContentAsString()).isEqualTo(retries.get(1).getResponse().getContentAsString());
        assertThat(count("personal_debt_payments")).isEqualTo(2);
        assertBalance(amit, "0");
        assertBalance(bank, "2000");
        pay(bearer, "same", debtRef, payment(1, "200.00", bank, "2026-12-01")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_PAYLOAD_MISMATCH"));
    }

    @Test
    void paymentValidationAndRedirects() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long amit = account(bearer, "Amit", "PERSON", null, "0");
        long card = account(bearer, "Card", "CUSTOM", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        long otherBank = account(otherBearer, "Other", "MONEY", "BANK", "1000");
        String debtRef = data(create("op", PersonalOperationTests.otherPaid("500.00", amit, food)).andExpect(status().isCreated()))
                .path("debts").get(0).path("debtRef").asText();
        pay(bearer, "short", debtRef, payment(0, "200.00", bank, "2026-12-01")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("INSUFFICIENT_BALANCE"));
        pay(bearer, "over", debtRef, payment(0, "500.01", bank, "2026-12-01")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("REPAYMENT_EXCEEDS_OUTSTANDING"));
        pay(bearer, "stale", debtRef, payment(3, "1.00", bank, "2026-12-01")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("REVISION_CONFLICT"));
        for (long invalid : List.of(amit, card, otherBank)) {
            pay(bearer, "account-" + invalid, debtRef, payment(0, "1.00", invalid, "2026-12-01")).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("REPAYMENT_ACCOUNT_INVALID"));
        }
        pay(bearer, "zero", debtRef, payment(0, "0.00", bank, "2026-12-01")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_AMOUNT"));
        pay(bearer, "precision", debtRef, payment(0, "1.001", bank, "2026-12-01")).andExpect(status().isBadRequest());
        Map<String, Object> unknown = payment(0, "1.00", bank, "2026-12-01");
        unknown.put("personAccountId", amit);
        pay(bearer, "unknown", debtRef, unknown).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.personAccountId").exists());
        mvc.perform(post(DEBTS + "/" + debtRef + "/payments").header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(payment(0, "1.00", bank, "2026-12-01")))).andExpect(status().isBadRequest());
        pay(otherBearer, "foreign", debtRef, payment(0, "1.00", otherBank, "2026-12-01")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("PERSONAL_DEBT_NOT_FOUND"));
        mvc.perform(get(DEBTS + "/" + debtRef).header("Authorization", otherBearer)).andExpect(status().isNotFound());
        for (String ref : List.of("origin:abc", "origin:0", "origin:999999999", "unknown")) {
            mvc.perform(get(DEBTS + "/" + ref).header("Authorization", bearer)).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.errorCode").value("PERSONAL_DEBT_NOT_FOUND"));
        }
        pay(bearer, "loan", "loan:1", payment(0, "1.00", bank, "2026-12-01")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("USE_LEGACY_REPAYMENT"));
        pay(bearer, "group", "group-origin:1", payment(0, "1.00", bank, "2026-12-01")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("USE_GROUP_SETTLEMENT"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch("/api/v1/accounts/" + bank + "/archive")
                .header("Authorization", bearer)).andExpect(status().isOk());
        pay(bearer, "archived", debtRef, payment(0, "1.00", bank, "2026-12-01")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("REPAYMENT_ACCOUNT_INVALID"));
        assertThat(count("personal_debt_payments")).isZero();
        assertThat(count("financial_transactions WHERE type = 'DEBT_PAYMENT'")).isZero();
    }

    @Test
    void correctionValidatesKindRevisionAndMovesDebtToNewPerson() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "2000");
        long amit = account(bearer, "Amit", "PERSON", null, "0");
        long rahul = account(bearer, "Rahul", "PERSON", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        long operationId = data(create("op", iPaid("1000.00", "400.00", bank, food, Map.of(amit, "600.00"), "2026-11-30"))
                .andExpect(status().isCreated())).path("operationId").asLong();
        correct(operationId, "kind", change(0, "Wrong", PersonalOperationTests.otherPaid("10", amit, food)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_PERSONAL_COMPONENT"));
        correct(operationId, "no-reason", change(0, " ", iPaid("1000.00", "400.00", bank, food, Map.of(rahul, "600.00"), "2026-11-30")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.reason").exists());
        correct(operationId, "no-replacement", change(0, "Fix", null)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.replacement").exists());
        reverse(operationId, "with-replacement", change(0, "Undo", PersonalOperationTests.otherPaid("10", amit, food)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.replacement").exists());
        correct(operationId, "foreign", change(0, "Fix", iPaid("1000.00", "400.00", bank, food, Map.of(rahul, "600.00"), "2026-11-30")),
                otherBearer).andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("PERSONAL_OPERATION_NOT_FOUND"));
        correct(operationId, "overspend", change(0, "Fix", iPaid("2500.00", "1900.00", bank, food, Map.of(amit, "600.00"), "2026-11-30")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("INSUFFICIENT_BALANCE"));

        JsonNode moved = data(correct(operationId, "move", change(0, "Rahul owed it",
                iPaid("1000.00", "400.00", bank, food, Map.of(rahul, "600.00"), "2026-11-30"))).andExpect(status().isOk()));
        assertThat(moved.path("debts")).hasSize(2);
        assertBalance(amit, "0");
        assertBalance(rahul, "600");
        assertBalance(bank, "1000");
        mvc.perform(get(DEBTS).header("Authorization", bearer).param("status", "OPEN")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].personAccountId").value(rahul))
                .andExpect(jsonPath("$.data.items[0].signedOutstanding").value(600.00));
        assertThat(count("account_entries WHERE entry_kind = 'CORRECTION_REVERSAL'")).isEqualTo(2);
        assertThat(count("account_entries WHERE entry_kind = 'CORRECTION_POST'")).isEqualTo(2);
        assertMonth("11", "400.00", 1);
    }

    @Test
    void failedCorrectionRollsBackEveryComponent() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "2000");
        long amit = account(bearer, "Amit", "PERSON", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        long operationId = data(create("op", iPaid("1000.00", "400.00", bank, food, Map.of(amit, "600.00"), "2026-11-30"))
                .andExpect(status().isCreated())).path("operationId").asLong();
        int entries = count("account_entries");
        doThrow(new IllegalStateException("simulated failure")).when(debtEvents)
                .saveAndFlush(argThat(event -> event != null && event.getEventKind() == DebtEventKind.CORRECTION_ADJUSTMENT));
        correct(operationId, "fail", change(0, "Fix", iPaid("1000.00", "500.00", bank, food, Map.of(amit, "500.00"), "2026-11-30")))
                .andExpect(status().isInternalServerError());
        assertThat(count("account_entries")).isEqualTo(entries);
        assertThat(count("personal_reporting_components")).isEqualTo(1);
        assertThat(count("personal_operation_revisions")).isEqualTo(1);
        assertThat(count("financial_write_requests WHERE operation_name = 'PERSONAL_EXPENSE_OPERATION_CORRECT'")).isZero();
        assertThat(jdbc.queryForObject("SELECT revision FROM personal_operations", Integer.class)).isZero();
        assertBalance(amit, "600");
        assertMonth("11", "400.00", 1);
    }

    @Test
    void dateAndCategoryCorrectionMovesReportsAndStatements() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "2000");
        long friend = account(bearer, "Rahul", "PERSON", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        long travel = category(bearer, "Travel", "EXPENSE");
        long operationId = data(create("op", PersonalOperationTests.otherPaid("1000.00", friend, food)).andExpect(status().isCreated()))
                .path("operationId").asLong();
        Map<String, Object> replacement = PersonalOperationTests.otherPaid("1000.00", friend, travel);
        replacement.put("transactionDate", "2026-12-05");
        JsonNode moved = data(correct(operationId, "move", change(0, "Wrong date", replacement)).andExpect(status().isOk()));
        String debtRef = moved.path("debts").get(0).path("debtRef").asText();
        assertThat(count("personal_debt_events")).as("a date-only correction leaves the debt basis untouched").isEqualTo(1);
        assertMonth("11", "0", 0);
        assertMonth("12", "1000.00", 1);
        mvc.perform(get("/api/v1/reports/category-summary").header("Authorization", bearer).param("type", "EXPENSE")
                        .param("fromDate", "2026-12-01").param("toDate", "2026-12-31")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.categories.length()").value(1))
                .andExpect(jsonPath("$.data.categories[0].categoryId").value(travel));
        pay(bearer, "pay", debtRef, payment(0, "250.00", bank, "2026-12-10")).andExpect(status().isCreated());

        statement(friend, "2026-11-01", "2026-11-30").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.openingBalance").value(0))
                .andExpect(jsonPath("$.data.closingBalance").value(0))
                .andExpect(jsonPath("$.data.transactions.items.length()").value(2));
        statement(friend, "2026-12-01", "2026-12-31").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.openingBalance").value(0))
                .andExpect(jsonPath("$.data.closingBalance").value(-750))
                .andExpect(jsonPath("$.data.transactions.items.length()").value(2))
                .andExpect(jsonPath("$.data.transactions.items[1].transactionType").value("DEBT_PAYMENT"))
                .andExpect(jsonPath("$.data.transactions.items[1].transactionDate").value("2026-12-10"));
        statement(bank, "2026-12-01", "2026-12-31").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.openingBalance").value(2000))
                .andExpect(jsonPath("$.data.closingBalance").value(1750));
        mvc.perform(get("/api/v1/reports/account-statement").header("Authorization", bearer).param("accountId", String.valueOf(friend))
                .param("fromDate", "2026-12-01").param("toDate", "2026-12-31")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("CLIENT_UPGRADE_REQUIRED"));
    }

    @Test
    void combinedDebtPagesRespectStatusOwnerAndStableOrdering() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "5000");
        long friend = account(bearer, "Friend", "PERSON", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        long lend = transaction("lend-page", Map.of("type", "LEND", "amount", new BigDecimal("100"),
                "transactionDate", "2026-11-30", "sourceAccountId", bank, "personAccountId", friend));
        long borrow = transaction("borrow-page", Map.of("type", "BORROW", "amount", new BigDecimal("200"),
                "transactionDate", "2026-11-30", "destinationAccountId", bank, "personAccountId", friend));
        mvc.perform(post("/api/v1/repayments").header("Authorization", bearer).header("Idempotency-Key", "close-lend")
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of("originalTransactionId", lend,
                        "amount", new BigDecimal("100"), "accountId", bank, "transactionDate", "2026-12-01"))))
                .andExpect(status().isCreated());
        JsonNode operation = data(create("page-direct", PersonalOperationTests.otherPaid("300.00", friend, food))
                .andExpect(status().isCreated()));
        String direct = operation.path("debts").get(0).path("debtRef").asText();

        reset(debtEvents);
        JsonNode first = data(mvc.perform(get(DEBTS).header("Authorization", bearer).param("size", "1")
                .param("page", "0").param("status", "OPEN")).andExpect(status().isOk()));
        assertThat(first.path("totalElements").longValue()).isEqualTo(2);
        assertThat(first.path("items").get(0).path("debtRef").stringValue()).isEqualTo(direct);
        assertThat(first.path("items").get(0).path("signedOutstanding").decimalValue()).isEqualByComparingTo("-300");
        JsonNode last = data(mvc.perform(get(DEBTS).header("Authorization", bearer).param("size", "1")
                .param("page", "1").param("status", "OPEN")).andExpect(status().isOk()));
        assertThat(last.path("items").get(0).path("debtRef").stringValue()).isEqualTo("loan:" + borrow);
        assertThat(last.path("items").get(0).path("signedOutstanding").decimalValue()).isEqualByComparingTo("-200");
        mvc.perform(get(DEBTS).header("Authorization", bearer).param("size", "1").param("page", "2")
                .param("status", "OPEN")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2)).andExpect(jsonPath("$.data.items.length()").value(0));
        mvc.perform(get(DEBTS).header("Authorization", bearer).param("status", "SETTLED"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.items[0].debtRef").value("loan:" + lend))
                .andExpect(jsonPath("$.data.items[0].direction").value("SETTLED"));
        mvc.perform(get(DEBTS).header("Authorization", otherBearer).param("personAccountId", String.valueOf(friend)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(0));
        verify(debtEvents, never()).positionsForUser(anyLong());
        jdbc.update("UPDATE financial_transactions SET person_account_id = NULL WHERE id = ?", borrow);
        mvc.perform(get(DEBTS).header("Authorization", bearer).param("originKind", "LEGACY_LOAN"))
                .andExpect(status().isInternalServerError());
    }

    @Test
    void legacyLoansStayOnRepaymentApiAndTotalsCombineOnce() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "5000");
        long amit = account(bearer, "Amit", "PERSON", null, "0");
        long rahul = account(bearer, "Rahul", "PERSON", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        long loan = transaction("lend", Map.of("type", "LEND", "amount", new BigDecimal("100"), "transactionDate", "2026-11-01",
                "sourceAccountId", bank, "personAccountId", rahul));
        mvc.perform(post("/api/v1/repayments").header("Authorization", bearer).header("Idempotency-Key", "repay")
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of("originalTransactionId", loan,
                                "amount", new BigDecimal("30"), "accountId", bank, "transactionDate", "2026-11-02"))))
                .andExpect(status().isCreated());
        JsonNode operation = data(create("op", iPaid("1000.00", "400.00", bank, food, Map.of(amit, "600.00"), "2026-11-30"))
                .andExpect(status().isCreated()));
        long operationTx = operation.path("transactionId").asLong();
        String debtRef = operation.path("debts").get(0).path("debtRef").asText();
        long payment = data(pay(bearer, "pay", debtRef, payment(0, "100.00", bank, "2026-12-01")).andExpect(status().isCreated()))
                .path("transactionId").asLong();

        mvc.perform(get(DEBTS).header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(2))
                .andExpect(jsonPath("$.data.totalElements").value(2));
        mvc.perform(get(DEBTS).header("Authorization", bearer).param("originKind", "LEGACY_LOAN")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].debtRef").value("loan:" + loan))
                .andExpect(jsonPath("$.data.items[0].signedOutstanding").value(70))
                .andExpect(jsonPath("$.data.items[0].revision").doesNotExist());
        mvc.perform(get(DEBTS).header("Authorization", bearer).param("personAccountId", String.valueOf(amit))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].originKind").value("DIRECT"));
        mvc.perform(get(DEBTS).header("Authorization", bearer).param("originKind", "GROUP")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(0));
        for (String[] invalid : List.of(new String[] {"status", "DONE"}, new String[] {"originKind", "OTHER"},
                new String[] {"size", "101"}, new String[] {"page", "-1"})) {
            mvc.perform(get(DEBTS).header("Authorization", bearer).param(invalid[0], invalid[1])).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
        }
        mvc.perform(get("/api/v1/repayments/outstanding").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1));
        mvc.perform(get("/api/v1/dashboard/outstanding").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.directPersonalReceivable").value(500.00))
                .andExpect(jsonPath("$.data.directPersonalPayable").value(0))
                .andExpect(jsonPath("$.data.combinedReceivable").value(570.00))
                .andExpect(jsonPath("$.data.combinedPayable").value(0));
        mvc.perform(get("/api/v1/reports/lending-borrowing").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalLent").value(100))
                .andExpect(jsonPath("$.data.currentReceivable").value(70))
                .andExpect(jsonPath("$.data.directPersonalReceivable").value(500.00))
                .andExpect(jsonPath("$.data.combinedReceivable").value(570.00));
        mvc.perform(get("/api/v1/dashboard/summary").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalReceivable").value(570));

        mvc.perform(post("/api/v1/repayments").header("Authorization", bearer).header("Idempotency-Key", "repay-op")
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of("originalTransactionId", operationTx,
                                "amount", new BigDecimal("10"), "accountId", bank, "transactionDate", "2026-12-01"))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_REPAYMENT_TRANSACTION"));
        mvc.perform(post("/api/v1/transactions").header("Authorization", bearer).header("Idempotency-Key", "generic")
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of("type", "DEBT_PAYMENT",
                                "amount", new BigDecimal("10"), "transactionDate", "2026-12-01", "destinationAccountId", bank,
                                "personAccountId", amit)))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_TRANSACTION_TYPE"));
        mvc.perform(put("/api/v1/transactions/" + payment).header("Authorization", bearer).header("Idempotency-Key", "edit")
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of("type", "EXPENSE",
                                "amount", new BigDecimal("10"), "transactionDate", "2026-12-01", "sourceAccountId", bank,
                                "categoryId", food))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("TRANSACTION_HAS_DEPENDENCIES"));
        mvc.perform(post("/api/v1/transactions/" + payment + "/reverse").header("Authorization", bearer)
                .header("Idempotency-Key", "reverse")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("TRANSACTION_HAS_DEPENDENCIES"));
        mvc.perform(get("/api/v1/capabilities").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.personalDebtPayments").value(true));
    }

    @Test
    void previewsMatchPostedEffectsAndWriteNothing() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "2000");
        long amit = account(bearer, "Amit", "PERSON", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        long foreign = account(otherBearer, "Other", "MONEY", "BANK", "5000");
        Map<String, Object> mixed = iPaid("1000.00", "400.00", bank, food, Map.of(amit, "600.00"), "2026-11-30");

        JsonNode created = data(preview(OPERATIONS + "/preview", mixed).andExpect(status().isOk()));
        assertThat(created.path("change").asText()).isEqualTo("CREATE");
        assertThat(created.path("ownExpenseAmount").decimalValue()).isEqualByComparingTo("400.00");
        assertThat(created.path("previousOwnExpenseAmount").isNull()).isTrue();
        assertThat(created.path("sufficientFunds").asBoolean()).isTrue();
        assertThat(created.path("moneyEffects").get(0).path("change").decimalValue()).isEqualByComparingTo("-1000.00");
        assertThat(created.path("moneyEffects").get(0).path("balanceBefore").decimalValue()).isEqualByComparingTo("2000.00");
        assertThat(created.path("moneyEffects").get(0).path("balanceAfter").decimalValue()).isEqualByComparingTo("1000.00");
        assertThat(created.path("debtEffects").get(0).path("debtRef").isNull()).isTrue();
        assertThat(created.path("debtEffects").get(0).path("outstandingAfter").decimalValue()).isEqualByComparingTo("600.00");
        assertThat(created.path("debtEffects").get(0).path("directionAfter").asText()).isEqualTo("RECEIVABLE");
        JsonNode broke = data(preview(OPERATIONS + "/preview",
                iPaid("3000.00", "0", bank, null, Map.of(amit, "3000.00"), "2026-11-30")).andExpect(status().isOk()));
        assertThat(broke.path("sufficientFunds").asBoolean()).isFalse();
        assertThat(broke.path("moneyEffects").get(0).path("sufficient").asBoolean()).isFalse();
        preview(OPERATIONS + "/preview", iPaid("1000.00", "400.00", bank, food, Map.of(amit, "500.00"), "2026-11-30"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_SPLIT"));
        preview(OPERATIONS + "/preview", iPaid("10.00", "0", foreign, null, Map.of(amit, "10.00"), "2026-11-30"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("ACCOUNT_NOT_FOUND"));
        assertThat(count("financial_transactions")).isZero();
        assertThat(count("financial_write_requests")).isZero();

        JsonNode operation = data(create("op", mixed).andExpect(status().isCreated()));
        long operationId = operation.path("operationId").asLong();
        String debtRef = operation.path("debts").get(0).path("debtRef").asText();
        pay(bearer, "collect", debtRef, payment(0, "600.00", bank, "2026-11-30")).andExpect(status().isCreated());
        Map<String, Object> correction = change(0, null, iPaid("1000.00", "600.00", bank, food, Map.of(amit, "400.00"), "2026-11-30"));
        correction.remove("reason");
        JsonNode corrected = data(preview(OPERATIONS + "/" + operationId + "/corrections/preview", correction).andExpect(status().isOk()));
        assertThat(corrected.path("change").asText()).isEqualTo("CORRECTION");
        assertThat(corrected.path("previousOwnExpenseAmount").decimalValue()).isEqualByComparingTo("400.00");
        assertThat(corrected.path("moneyEffects").size()).isZero();
        assertThat(corrected.path("debtEffects").get(0).path("debtRef").asText()).isEqualTo(debtRef);
        assertThat(corrected.path("debtEffects").get(0).path("outstandingBefore").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(corrected.path("debtEffects").get(0).path("change").decimalValue()).isEqualByComparingTo("-200.00");
        assertThat(corrected.path("debtEffects").get(0).path("directionAfter").asText()).isEqualTo("PAYABLE");
        preview(OPERATIONS + "/" + operationId + "/corrections/preview", change(3, null, iPaid("1000.00", "600.00", bank, food,
                Map.of(amit, "400.00"), "2026-11-30"))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("REVISION_CONFLICT"));
        mvc.perform(post(OPERATIONS + "/" + operationId + "/corrections/preview").header("Authorization", otherBearer)
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(correction)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("PERSONAL_OPERATION_NOT_FOUND"));
        assertThat(count("personal_operation_revisions")).isEqualTo(1);

        correction.put("reason", "Amit only owed 400");
        correct(operationId, "fix", correction).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.debts[0].signedOutstanding").value(-200.00));
        JsonNode reversal = data(preview(OPERATIONS + "/" + operationId + "/reverse/preview", Map.of("expectedRevision", 1))
                .andExpect(status().isOk()));
        assertThat(reversal.path("ownExpenseAmount").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(reversal.path("previousOwnExpenseAmount").decimalValue()).isEqualByComparingTo("600.00");
        assertThat(reversal.path("moneyEffects").get(0).path("change").decimalValue()).isEqualByComparingTo("1000.00");
        assertThat(reversal.path("debtEffects").get(0).path("outstandingAfter").decimalValue()).isEqualByComparingTo("-600.00");
        reverse(operationId, "undo", change(1, "Duplicate", null)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.debts[0].signedOutstanding").value(-600.00));
        assertBalance(bank, "2600");
        preview(OPERATIONS + "/" + operationId + "/reverse/preview", Map.of("expectedRevision", 2))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("TRANSACTION_ALREADY_REVERSED"));
        mvc.perform(get("/api/v1/capabilities").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.personalOperationPreview").value(true));
    }

    private ResultActions preview(String path, Map<String, Object> request) throws Exception {
        return mvc.perform(post(path).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(request)));
    }

    private Map<String, Object> payment(int revision, String amount, long money, String date) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("expectedRevision", revision);
        request.put("amount", new BigDecimal(amount));
        request.put("moneyAccountId", money);
        request.put("transactionDate", date);
        return request;
    }

    private static Map<String, Object> change(int revision, String reason, Map<String, Object> replacement) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("expectedRevision", revision);
        request.put("reason", reason);
        if (replacement != null) request.put("replacement", replacement);
        return request;
    }

    private static Map<String, Object> iPaid(String paid, String own, long money, Long category, Map<Long, String> shares, String date) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("kind", "I_PAID_FOR_OTHERS");
        request.put("paidAmount", new BigDecimal(paid));
        request.put("ownExpenseAmount", new BigDecimal(own));
        request.put("moneyAccountId", money);
        if (category != null) request.put("expenseCategoryId", category);
        request.put("shares", shares.entrySet().stream()
                .map(share -> Map.of("personAccountId", share.getKey(), "amount", new BigDecimal(share.getValue()))).toList());
        request.put("transactionDate", date);
        return request;
    }

    private ResultActions create(String key, Map<String, Object> request) throws Exception {
        return mvc.perform(post(OPERATIONS).header("Authorization", bearer).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request)));
    }

    private ResultActions correct(long operationId, String key, Map<String, Object> request) throws Exception {
        return correct(operationId, key, request, bearer);
    }

    private ResultActions correct(long operationId, String key, Map<String, Object> request, String authorization) throws Exception {
        return mvc.perform(post(OPERATIONS + "/" + operationId + "/corrections").header("Authorization", authorization)
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request)));
    }

    private ResultActions reverse(long operationId, String key, Map<String, Object> request) throws Exception {
        return mvc.perform(post(OPERATIONS + "/" + operationId + "/reverse").header("Authorization", bearer)
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request)));
    }

    private ResultActions pay(String authorization, String key, String debtRef, Map<String, Object> request) throws Exception {
        return mvc.perform(post(DEBTS + "/" + debtRef + "/payments").header("Authorization", authorization)
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request)));
    }

    private ResultActions statement(long accountId, String from, String to) throws Exception {
        return mvc.perform(get("/api/v1/reports/account-statement").header("Authorization", bearer).header(CONTRACT, "2")
                .param("accountId", String.valueOf(accountId)).param("fromDate", from).param("toDate", to));
    }

    private long transaction(String key, Map<String, Object> body) throws Exception {
        return data(mvc.perform(post("/api/v1/transactions").header("Authorization", bearer).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body))).andExpect(status().isCreated()))
                .path("id").asLong();
    }

    private List<MvcResult> concurrently(Callable<MvcResult> first, Callable<MvcResult> second) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<MvcResult> a = executor.submit(() -> {
                start.await();
                return first.call();
            });
            Future<MvcResult> b = executor.submit(() -> {
                start.await();
                return second.call();
            });
            start.countDown();
            return List.of(a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }
    }

    private JsonNode data(ResultActions actions) throws Exception {
        return mapper.readTree(actions.andReturn().getResponse().getContentAsString()).path("data");
    }

    private int count(String tableAndFilter) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + tableAndFilter, Integer.class);
    }

    private long account(String authorization, String name, String group, String type, String balance) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("accountGroup", group);
        if (type != null) body.put("accountType", type);
        body.put("openingBalance", new BigDecimal(balance));
        return data(mvc.perform(post("/api/v1/accounts").header("Authorization", authorization)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)))
                .andExpect(status().isCreated())).path("id").asLong();
    }

    private long category(String authorization, String name, String type) throws Exception {
        return data(mvc.perform(post("/api/v1/categories").header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("name", name, "type", type)))).andExpect(status().isCreated())).path("id").asLong();
    }

    private void assertBalance(long accountId, String expected) throws Exception {
        JsonNode data = data(mvc.perform(get("/api/v1/accounts/" + accountId + "/balance").header("Authorization", bearer))
                .andExpect(status().isOk()));
        assertThat(new BigDecimal(data.path("balance").asText())).isEqualByComparingTo(expected);
    }

    private void assertMonth(String month, String expenses, long count) throws Exception {
        JsonNode data = data(mvc.perform(get("/api/v1/reports/monthly-summary").header("Authorization", bearer)
                .param("year", "2026").param("month", month)).andExpect(status().isOk()));
        assertThat(data.path("totalExpenses").decimalValue()).isEqualByComparingTo(expenses);
        assertThat(data.path("totalIncome").decimalValue()).isEqualByComparingTo("0");
        assertThat(data.path("transactionCount").asLong()).isEqualTo(count);
    }
}
