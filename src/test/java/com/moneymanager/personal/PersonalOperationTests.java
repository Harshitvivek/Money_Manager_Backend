package com.moneymanager.personal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moneymanager.personal.repository.PersonalDebtEventRepository;
import com.moneymanager.security.JwtService;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.hamcrest.Matchers;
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
class PersonalOperationTests {
    static final String OPERATIONS = "/api/v1/personal-expense-operations";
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
        clean(jdbc);
        jdbc.update("DELETE FROM refresh_tokens");
        jdbc.update("DELETE FROM pending_registrations");
        jdbc.update("DELETE FROM otp_verifications");
        jdbc.update("DELETE FROM users");
        bearer = "Bearer " + jwt.createAccessToken(createUser(users, passwords, "+919876543210").getId());
        otherBearer = "Bearer " + jwt.createAccessToken(createUser(users, passwords, "+919876543211").getId());
    }

    @AfterEach
    void cleanUp() {
        reset(debtEvents);
        clean(jdbc);
    }

    /** Other test classes delete the shared ledger tables, so personal rows must never outlive this class. */
    static void clean(JdbcTemplate jdbc) {
        for (String table : List.of("personal_debt_payments", "personal_debt_events", "personal_debt_origins", "personal_reporting_components",
                "personal_operation_revisions", "personal_operations", "repayments", "transaction_dependencies",
                "financial_transaction_categories", "transaction_revisions", "account_entries", "financial_write_requests",
                "financial_transactions", "accounts", "categories")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    @Test
    void someonePaysMyExpenseWithoutMoneyMovement() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "0");
        long payer = account(bearer, "Rahul", "PERSON", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        JsonNode data = data(create(bearer, "pob-a", otherPaid("1000.00", payer, food)).andExpect(status().isCreated()));
        assertThat(data.path("kind").asText()).isEqualTo("OTHER_PAID_FOR_ME");
        assertThat(data.path("revision").asInt()).isZero();
        assertThat(data.path("paidAmount").decimalValue()).isEqualByComparingTo("1000.00");
        assertThat(data.path("ownExpenseAmount").decimalValue()).isEqualByComparingTo("1000.00");
        assertThat(data.path("components")).hasSize(2);
        assertThat(data.path("components").get(0).path("kind").asText()).isEqualTo("PERSON");
        assertThat(data.path("components").get(0).path("signedAmount").decimalValue()).isEqualByComparingTo("-1000.00");
        assertThat(data.path("components").get(1).path("kind").asText()).isEqualTo("EXPENSE");
        assertThat(data.path("components").get(1).path("categoryId").asLong()).isEqualTo(food);
        assertThat(data.path("debts").get(0).path("direction").asText()).isEqualTo("PAYABLE");
        assertThat(data.path("debts").get(0).path("signedOutstanding").decimalValue()).isEqualByComparingTo("-1000.00");
        assertThat(data.path("components").get(0).path("debtRef").asText())
                .isEqualTo(data.path("debts").get(0).path("debtRef").asText());
        assertBalance(bank, "0");
        assertBalance(payer, "-1000");
        assertExpenses("1000.00", 1);
        assertCategory(food, "1000.00");
        assertThat(count("financial_transactions WHERE type = 'ON_BEHALF'")).isEqualTo(1);
        assertThat(count("account_entries WHERE effective_date = DATE '2026-11-30'")).isEqualTo(1);
    }

    @Test
    void iPaySolelyForAnotherPersonCreatesReceivableAndNoExpense() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "2000");
        long friend = account(bearer, "Amit", "PERSON", null, "0");
        JsonNode data = data(create(bearer, "pob-b", iPaid("1000.00", "0.00", bank, null, Map.of(friend, "1000.00")))
                .andExpect(status().isCreated()));
        assertThat(data.path("ownExpenseAmount").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(data.path("components")).hasSize(2);
        assertThat(data.path("components").get(0).path("kind").asText()).isEqualTo("MONEY");
        assertThat(data.path("components").get(1).path("signedAmount").decimalValue()).isEqualByComparingTo("1000.00");
        assertThat(data.path("debts").get(0).path("direction").asText()).isEqualTo("RECEIVABLE");
        assertBalance(bank, "1000");
        assertBalance(friend, "1000");
        assertExpenses("0", 0);
        assertThat(count("personal_reporting_components")).isZero();
    }

    @Test
    void mixedPaymentPostsOwnShareAndReceivablesOnce() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "2000");
        long amit = account(bearer, "Amit", "PERSON", null, "0");
        long rahul = account(bearer, "Rahul", "PERSON", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        transaction(bearer, "plain", Map.of("type", "EXPENSE", "amount", new BigDecimal("50.00"),
                "transactionDate", "2026-11-02", "sourceAccountId", bank, "categoryId", food)).andExpect(status().isCreated());
        JsonNode data = data(create(bearer, "pob-mixed", iPaid("1000.00", "400.00", bank, food,
                Map.of(amit, "350.00", rahul, "250.00"))).andExpect(status().isCreated()));
        assertThat(data.path("components")).hasSize(4);
        assertThat(data.path("debts")).hasSize(2);
        assertBalance(bank, "950");
        assertBalance(amit, "350");
        assertBalance(rahul, "250");
        assertExpenses("450.00", 2);
        assertCategory(food, "450.00");
        mvc.perform(get("/api/v1/dashboard/monthly-summary").header("Authorization", bearer).param("year", "2026").param("month", "11"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.expenses").value(450.00))
                .andExpect(jsonPath("$.data.income").value(0));
        long transactionId = data.path("transactionId").asLong();
        mvc.perform(get("/api/v1/transactions/" + transactionId).header("Authorization", bearer).header(CONTRACT, "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.type").value("ON_BEHALF"))
                .andExpect(jsonPath("$.data.amount").value(1000.00))
                .andExpect(jsonPath("$.data.operationId").value(data.path("operationId").asLong()))
                .andExpect(jsonPath("$.data.ownExpenseAmount").value(400.00))
                .andExpect(jsonPath("$.data.components.length()").value(4));
    }

    @Test
    void otherPaidLargerBillButOnlyMyShareIsRecorded() throws Exception {
        long payer = account(bearer, "Rahul", "PERSON", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        create(bearer, "pob-share", otherPaid("400.00", payer, food)).andExpect(status().isCreated());
        assertBalance(payer, "-400");
        assertExpenses("400.00", 1);
    }

    @Test
    void exactRetryReplaysIdenticalBytesAndChangedPayloadConflicts() throws Exception {
        long payer = account(bearer, "Rahul", "PERSON", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        String first = create(bearer, "same", otherPaid("1000.00", payer, food)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String second = create(bearer, "same", otherPaid("1000", payer, food)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        assertThat(second).isEqualTo(first);
        create(bearer, "same", otherPaid("999.99", payer, food)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_PAYLOAD_MISMATCH"));
        transaction(bearer, "same", Map.of("type", "EXPENSE", "amount", new BigDecimal("1"), "transactionDate", "2026-11-30",
                "sourceAccountId", payer, "categoryId", food)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_PAYLOAD_MISMATCH"));
        assertThat(count("personal_operations")).isEqualTo(1);
        assertThat(count("account_entries")).isEqualTo(1);
        assertBalance(payer, "-1000");
    }

    @Test
    void legacyKeysAndMissingKeysAreRejected() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long payer = account(bearer, "Rahul", "PERSON", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        transaction(bearer, "legacy", Map.of("type", "EXPENSE", "amount", new BigDecimal("10"), "transactionDate", "2026-11-30",
                "sourceAccountId", bank, "categoryId", food)).andExpect(status().isCreated());
        create(bearer, "legacy", otherPaid("10", payer, food)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_PAYLOAD_MISMATCH"));
        create(bearer, "bad key!", otherPaid("10", payer, food)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("BAD_REQUEST"));
        mvc.perform(post(OPERATIONS).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(otherPaid("10", payer, food)))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("BAD_REQUEST"));
        assertThat(count("personal_operations")).isZero();
    }

    @Test
    void rejectsForeignArchivedAndWrongGroupReferences() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "1000");
        long person = account(bearer, "Rahul", "PERSON", null, "0");
        long custom = account(bearer, "Gold", "CUSTOM", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        long salary = category(bearer, "Salary", "INCOME");
        long foreignPerson = account(otherBearer, "Foreign", "PERSON", null, "0");
        long foreignFood = category(otherBearer, "Foreign food", "EXPENSE");
        create(bearer, "k1", otherPaid("10", foreignPerson, food)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("ACCOUNT_NOT_FOUND"));
        create(bearer, "k2", otherPaid("10", person, foreignFood)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_CATEGORY"));
        create(bearer, "k3", otherPaid("10", custom, food)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("PERSON_ACCOUNT_REQUIRED"));
        create(bearer, "k4", otherPaid("10", bank, food)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("PERSON_ACCOUNT_REQUIRED"));
        create(bearer, "k5", iPaid("10", "0", person, null, Map.of(custom, "10"))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("MONEY_ACCOUNT_REQUIRED"));
        create(bearer, "k6", iPaid("10", "0", bank, null, Map.of(foreignPerson, "10"))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("ACCOUNT_NOT_FOUND"));
        create(bearer, "k7", otherPaid("10", person, salary)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("CATEGORY_TYPE_MISMATCH"));
        create(bearer, "k8", iPaid("10", "0", bank, null, Map.of(bank, "10"))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_SPLIT"));
        mvc.perform(patch("/api/v1/categories/" + food + "/deactivate").header("Authorization", bearer)).andExpect(status().isOk());
        create(bearer, "k9", otherPaid("10", person, food)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_CATEGORY"));
        long rent = category(bearer, "Rent", "EXPENSE");
        mvc.perform(patch("/api/v1/accounts/" + person + "/archive").header("Authorization", bearer)).andExpect(status().isOk());
        create(bearer, "k10", otherPaid("10", person, rent)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("ACCOUNT_ARCHIVED"));
        assertThat(count("financial_transactions")).isZero();
        assertThat(count("financial_write_requests")).isZero();
    }

    @Test
    void rejectsInvalidAmountsSplitsAndKindFields() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "1000");
        long amit = account(bearer, "Amit", "PERSON", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        expectError(iPaid("100", "40", bank, food, Map.of(amit, "59.99")), "INVALID_SPLIT");
        expectError(iPaid("100", "0", bank, null, Map.of(amit, "100.01")), "INVALID_SPLIT");
        expectError(iPaid("100", "100", bank, food, Map.of()), "INVALID_SPLIT");
        expectError(iPaid("100", "0", bank, null, Map.of(amit, "0")), "INVALID_AMOUNT");
        expectError(iPaid("100", "-1", bank, food, Map.of(amit, "101")), "INVALID_AMOUNT");
        expectError(iPaid("100.001", "0", bank, null, Map.of(amit, "100.001")), "INVALID_AMOUNT");
        expectError(iPaid("100", "40", bank, null, Map.of(amit, "60")), "INVALID_PERSONAL_COMPONENT");
        expectError(iPaid("100", "0", bank, food, Map.of(amit, "100")), "INVALID_PERSONAL_COMPONENT");
        expectError(otherPaid("123456789012345678", amit, food), "INVALID_AMOUNT");
        expectError(otherPaid("0.00", amit, food), "INVALID_AMOUNT");
        Map<String, Object> stringAmount = otherPaid("10", amit, food);
        stringAmount.put("attributableAmount", "10.00");
        expectError(stringAmount, "INVALID_AMOUNT");
        Map<String, Object> mixedKind = otherPaid("10", amit, food);
        mixedKind.put("moneyAccountId", bank);
        expectError(mixedKind, "INVALID_PERSONAL_COMPONENT");
        Map<String, Object> mixedAmount = otherPaid("10", amit, food);
        mixedAmount.put("paidAmount", new BigDecimal("10"));
        expectError(mixedAmount, "INVALID_PERSONAL_COMPONENT");
        Map<String, Object> badKind = otherPaid("10", amit, food);
        badKind.put("kind", "LEND");
        expectError(badKind, "INVALID_PERSONAL_COMPONENT");
        Map<String, Object> duplicate = iPaid("20", "0", bank, null, Map.of());
        duplicate.put("shares", List.of(Map.of("personAccountId", amit, "amount", new BigDecimal("10")),
                Map.of("personAccountId", amit, "amount", new BigDecimal("10"))));
        expectError(duplicate, "INVALID_SPLIT");
        Map<String, Object> unknown = otherPaid("10", amit, food);
        unknown.put("userId", 99);
        create(bearer, "unknown", unknown).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR")).andExpect(jsonPath("$.errors.userId").exists());
        Map<String, Object> unknownShareField = iPaid("20", "0", bank, null, Map.of());
        unknownShareField.put("shares", List.of(Map.of("personAccountId", amit, "amount", new BigDecimal("20"), "percent", 1)));
        create(bearer, "unknown-share", unknownShareField).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
        Map<String, Object> longDescription = otherPaid("10", amit, food);
        longDescription.put("description", "x".repeat(501));
        create(bearer, "long", longDescription).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
        assertThat(count("personal_operations")).isZero();
        String body = create(bearer, "max", otherPaid("99999999999999999.99", amit, food)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        assertThat(body).contains("\"paidAmount\":99999999999999999.99");
        assertThat(jdbc.queryForObject("SELECT paid_amount FROM personal_operations", BigDecimal.class))
                .isEqualByComparingTo("99999999999999999.99");
    }

    @Test
    void enforcesInsufficientFundsOnlyWhenMoneyDecreases() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long amit = account(bearer, "Amit", "PERSON", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        create(bearer, "too-much", iPaid("100.01", "0", bank, null, Map.of(amit, "100.01"))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("INSUFFICIENT_BALANCE"));
        create(bearer, "not-received", otherPaid("5000", amit, food)).andExpect(status().isCreated());
        create(bearer, "exact", iPaid("100", "0", bank, null, Map.of(amit, "100"))).andExpect(status().isCreated());
        assertBalance(bank, "0");
        assertBalance(amit, "-4900");
    }

    @Test
    void failureInAnyComponentRollsBackEverythingAndSameKeyRetrySucceeds() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "1000");
        long amit = account(bearer, "Amit", "PERSON", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        Map<String, Object> request = iPaid("1000", "400", bank, food, Map.of(amit, "600"));
        doThrow(new IllegalStateException("simulated debt event failure")).when(debtEvents).saveAndFlush(any());
        create(bearer, "atomic", request).andExpect(status().isInternalServerError());
        for (String table : List.of("financial_transactions", "account_entries", "personal_operations",
                "personal_reporting_components", "personal_debt_origins", "personal_debt_events",
                "personal_operation_revisions", "financial_write_requests", "transaction_dependencies",
                "financial_transaction_categories")) {
            assertThat(count(table)).as(table).isZero();
        }
        assertBalance(bank, "1000");
        reset(debtEvents);
        create(bearer, "atomic", request).andExpect(status().isCreated());
        assertBalance(bank, "0");
        assertBalance(amit, "600");
        assertExpenses("400.00", 1);
    }

    @Test
    void concurrentSameKeyCreatesOneOperation() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "1000");
        long amit = account(bearer, "Amit", "PERSON", null, "0");
        Map<String, Object> request = iPaid("1000", "0", bank, null, Map.of(amit, "1000"));
        List<MvcResult> results = concurrently(() -> create(bearer, "same-key", request).andReturn(),
                () -> create(bearer, "same-key", request).andReturn());
        assertThat(results.get(0).getResponse().getStatus()).isEqualTo(201);
        assertThat(results.get(1).getResponse().getStatus()).isEqualTo(201);
        assertThat(results.get(0).getResponse().getContentAsString()).isEqualTo(results.get(1).getResponse().getContentAsString());
        assertThat(count("personal_operations")).isEqualTo(1);
        assertBalance(bank, "0");
        assertBalance(amit, "1000");
    }

    @Test
    void concurrentDifferentKeysCannotOverdraw() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "1000");
        long amit = account(bearer, "Amit", "PERSON", null, "0");
        Map<String, Object> request = iPaid("700", "0", bank, null, Map.of(amit, "700"));
        List<MvcResult> results = concurrently(() -> create(bearer, "first", request).andReturn(),
                () -> create(bearer, "second", request).andReturn());
        assertThat(results.stream().map(result -> result.getResponse().getStatus()).toList()).containsExactlyInAnyOrder(201, 409);
        assertBalance(bank, "300");
        assertBalance(amit, "700");
    }

    @Test
    void genericTransactionApisCannotCreateCorrectOrRepayOperations() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "1000");
        long amit = account(bearer, "Amit", "PERSON", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        transaction(bearer, "generic", Map.of("type", "ON_BEHALF", "amount", new BigDecimal("10"),
                "transactionDate", "2026-11-30", "sourceAccountId", bank, "categoryId", food))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_TRANSACTION_TYPE"));
        long transactionId = data(create(bearer, "op", iPaid("100", "40", bank, food, Map.of(amit, "60")))
                .andExpect(status().isCreated())).path("transactionId").asLong();
        Map<String, Object> update = Map.of("type", "EXPENSE", "amount", new BigDecimal("10"), "transactionDate", "2026-11-30",
                "sourceAccountId", bank, "categoryId", food);
        mvc.perform(put("/api/v1/transactions/" + transactionId).header("Authorization", bearer).header("Idempotency-Key", "upd")
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(update)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("TRANSACTION_HAS_DEPENDENCIES"));
        mvc.perform(post("/api/v1/transactions/" + transactionId + "/reverse").header("Authorization", bearer)
                .header("Idempotency-Key", "rev")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("TRANSACTION_HAS_DEPENDENCIES"));
        mvc.perform(post("/api/v1/repayments").header("Authorization", bearer).header("Idempotency-Key", "repay")
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of("originalTransactionId", transactionId,
                        "amount", new BigDecimal("10"), "accountId", bank, "transactionDate", "2026-11-30"))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_REPAYMENT_TRANSACTION"));
        assertBalance(bank, "900");
        assertBalance(amit, "60");
    }

    @Test
    void oldClientsAreGatedOnlyAfterUserOwnsNewKinds() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "1000");
        long amit = account(bearer, "Amit", "PERSON", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        mvc.perform(get("/api/v1/transactions").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(header().stringValues("Vary", Matchers.hasItem(CONTRACT)));
        create(bearer, "op", iPaid("100", "40", bank, food, Map.of(amit, "60"))).andExpect(status().isCreated());
        for (String path : List.of("/api/v1/transactions", "/api/v1/transactions/recent", "/api/v1/dashboard/recent-transactions")) {
            mvc.perform(get(path).header("Authorization", bearer)).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.errorCode").value("CLIENT_UPGRADE_REQUIRED"));
            mvc.perform(get(path).header("Authorization", bearer).header(CONTRACT, "2")).andExpect(status().isOk());
        }
        mvc.perform(get("/api/v1/reports/account-statement").header("Authorization", bearer).param("accountId", String.valueOf(bank))
                .param("fromDate", "2026-01-01").param("toDate", "2026-12-31")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("CLIENT_UPGRADE_REQUIRED"));
        mvc.perform(get("/api/v1/reports/account-statement").header("Authorization", bearer).header(CONTRACT, "2")
                .param("accountId", String.valueOf(bank)).param("fromDate", "2026-01-01").param("toDate", "2026-12-31"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.transactions.items[0].transactionType").value("ON_BEHALF"));
        mvc.perform(get("/api/v1/dashboard/recent-transactions").header("Authorization", bearer).header(CONTRACT, "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].type").value("ON_BEHALF"))
                .andExpect(jsonPath("$.data[0].components.length()").value(3))
                .andExpect(jsonPath("$.data[0].ownExpenseAmount").value(40.00));
        mvc.perform(get("/api/v1/transactions").header("Authorization", otherBearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(0));
        mvc.perform(get("/api/v1/dashboard/recent-transactions").header("Authorization", otherBearer)).andExpect(status().isOk());
    }

    @Test
    void operationsAndRevisionsAreOwnerOnlyAndCapabilitiesAreReported() throws Exception {
        long payer = account(bearer, "Rahul", "PERSON", null, "0");
        long food = category(bearer, "Food", "EXPENSE");
        JsonNode created = data(create(bearer, "op", otherPaid("12.34", payer, food)).andExpect(status().isCreated()));
        long operationId = created.path("operationId").asLong();
        JsonNode fetched = data(mvc.perform(get(OPERATIONS + "/" + operationId).header("Authorization", bearer)).andExpect(status().isOk()));
        assertThat(fetched).isEqualTo(created);
        mvc.perform(get(OPERATIONS + "/" + operationId + "/revisions").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].changeKind").value("CREATE"))
                .andExpect(jsonPath("$.data[0].after.operationId").value(operationId));
        mvc.perform(get(OPERATIONS + "/" + operationId).header("Authorization", otherBearer)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("PERSONAL_OPERATION_NOT_FOUND"));
        mvc.perform(get(OPERATIONS + "/" + operationId + "/revisions").header("Authorization", otherBearer)).andExpect(status().isNotFound());
        mvc.perform(get(OPERATIONS + "/" + operationId)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/capabilities").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.financialContract").value(2))
                .andExpect(jsonPath("$.data.personalExpenseOperations").value(true));
    }

    private void expectError(Map<String, Object> request, String code) throws Exception {
        create(bearer, "invalid", request).andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value(code));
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

    static Map<String, Object> otherPaid(String amount, long payer, long category) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("kind", "OTHER_PAID_FOR_ME");
        request.put("attributableAmount", new BigDecimal(amount));
        request.put("payerPersonAccountId", payer);
        request.put("expenseCategoryId", category);
        request.put("transactionDate", "2026-11-30");
        request.put("description", "Dinner");
        return request;
    }

    private Map<String, Object> iPaid(String paid, String own, long money, Long category, Map<Long, String> shares) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("kind", "I_PAID_FOR_OTHERS");
        request.put("paidAmount", new BigDecimal(paid));
        request.put("ownExpenseAmount", new BigDecimal(own));
        request.put("moneyAccountId", money);
        if (category != null) request.put("expenseCategoryId", category);
        request.put("shares", shares.entrySet().stream()
                .map(share -> Map.of("personAccountId", share.getKey(), "amount", new BigDecimal(share.getValue()))).toList());
        request.put("transactionDate", "2026-11-30");
        return request;
    }

    private ResultActions create(String authorization, String key, Map<String, Object> request) throws Exception {
        return mvc.perform(post(OPERATIONS).header("Authorization", authorization).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request)));
    }

    private ResultActions transaction(String authorization, String key, Map<String, Object> request) throws Exception {
        return mvc.perform(post("/api/v1/transactions").header("Authorization", authorization).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request)));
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

    private void assertExpenses(String expected, long count) throws Exception {
        JsonNode data = data(mvc.perform(get("/api/v1/reports/monthly-summary").header("Authorization", bearer)
                .param("year", "2026").param("month", "11")).andExpect(status().isOk()));
        assertThat(data.path("totalExpenses").decimalValue()).isEqualByComparingTo(expected);
        assertThat(data.path("totalIncome").decimalValue()).isEqualByComparingTo("0");
        assertThat(data.path("transactionCount").asLong()).isEqualTo(count);
    }

    private void assertCategory(long categoryId, String expected) throws Exception {
        JsonNode data = data(mvc.perform(get("/api/v1/reports/category-summary").header("Authorization", bearer)
                .param("type", "EXPENSE").param("fromDate", "2026-11-01").param("toDate", "2026-11-30")).andExpect(status().isOk()));
        assertThat(data.path("totalAmount").decimalValue()).isEqualByComparingTo(expected);
        assertThat(data.path("categories").get(0).path("categoryId").asLong()).isEqualTo(categoryId);
        assertThat(data.path("categories").get(0).path("totalAmount").decimalValue()).isEqualByComparingTo(expected);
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
