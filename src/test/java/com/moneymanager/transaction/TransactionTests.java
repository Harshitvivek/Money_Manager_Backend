package com.moneymanager.transaction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moneymanager.security.JwtService;
import com.moneymanager.transaction.entity.EntryKind;
import com.moneymanager.transaction.entity.AccountEntry;
import com.moneymanager.transaction.entity.TransactionType;
import com.moneymanager.transaction.repository.AccountEntryRepository;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TransactionTests {
    private static final String PATH = "/api/v1/transactions";
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwords;
    @Autowired private JwtService jwt;
    @MockitoSpyBean private AccountEntryRepository entries;
    private User firstUser;
    private User secondUser;
    private String bearer;
    private String otherBearer;

    @BeforeEach
    void setUp() {
        cleanFinancialData();
        jdbc.update("DELETE FROM accounts");
        jdbc.update("DELETE FROM categories");
        jdbc.update("DELETE FROM refresh_tokens");
        jdbc.update("DELETE FROM pending_registrations");
        jdbc.update("DELETE FROM otp_verifications");
        jdbc.update("DELETE FROM users");
        firstUser = createUser("+919876543210");
        secondUser = createUser("+919876543211");
        bearer = "Bearer " + jwt.createAccessToken(firstUser.getId());
        otherBearer = "Bearer " + jwt.createAccessToken(secondUser.getId());
    }

    @AfterEach
    void cleanUp() {
        cleanFinancialData();
        jdbc.update("DELETE FROM accounts");
        jdbc.update("DELETE FROM categories");
    }

    @Test
    void financialScenarioAndAllTransactionTypesHaveCorrectBalances() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "50000");
        long wallet = account(bearer, "Wallet", "MONEY", "WALLET", "0");
        long rahul = account(bearer, "Rahul", "PERSON", null, "0");
        long amit = account(bearer, "Amit", "PERSON", null, "0");
        long expenseCategory = category(bearer, "Food", "EXPENSE");
        long incomeCategory = category(bearer, "Salary", "INCOME");
        create("expense", request("EXPENSE", "5000", bank, null, null, expenseCategory)).andExpect(status().isCreated());
        create("lend", request("LEND", "10000", bank, null, rahul, null)).andExpect(status().isCreated());
        create("borrow", request("BORROW", "20000", null, bank, amit, null)).andExpect(status().isCreated());
        assertBalance(bank, "55000.00");
        assertBalance(rahul, "10000.00");
        assertBalance(amit, "-20000.00");
        create("income", request("INCOME", "1000", null, bank, null, incomeCategory)).andExpect(status().isCreated());
        create("transfer", request("TRANSFER", "2500", bank, wallet, null, null)).andExpect(status().isCreated());
        assertBalance(bank, "53500.00");
        assertBalance(wallet, "2500.00");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_transactions", Integer.class)).isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_entries", Integer.class)).isEqualTo(8);
        mvc.perform(get("/api/v1/accounts/" + bank + "/statement").header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.balance").value(53500))
                .andExpect(jsonPath("$.data.transactions.length()").value(5));
    }

    @Test
    void ordinaryTransactionsCanOmitMoneyAccountsButPersonAccountsRemainRequired() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long rahul = account(bearer, "Rahul", "PERSON", null, "0");
        long amit = account(bearer, "Amit", "PERSON", null, "0");
        long expenseCategory = category(bearer, "Food", "EXPENSE");
        long incomeCategory = category(bearer, "Salary", "INCOME");

        MvcResult expenseResult = create("expense-without-money", request("EXPENSE", "30", null, null, null, expenseCategory))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.sourceAccountId").doesNotExist())
                .andReturn();
        long expenseId = responseId(expenseResult);
        create("income-without-money", request("INCOME", "20", null, null, null, incomeCategory))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.destinationAccountId").doesNotExist());
        create("lend-without-money", request("LEND", "10", null, null, rahul, null))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.sourceAccountId").doesNotExist());
        create("borrow-without-money", request("BORROW", "15", null, null, amit, null))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.destinationAccountId").doesNotExist());

        assertBalance(bank, "100.00");
        assertBalance(rahul, "10.00");
        assertBalance(amit, "-15.00");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_entries", Integer.class)).isEqualTo(2);

        update(expenseId, "expense-add-money", request("EXPENSE", "30", bank, null, null, expenseCategory))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sourceAccountId").value(bank));
        assertBalance(bank, "70.00");

        update(expenseId, "expense-remove-money", request("EXPENSE", "30", null, null, null, expenseCategory))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sourceAccountId").doesNotExist());
        assertBalance(bank, "100.00");

        create("lend-needs-person", request("LEND", "10", null, null, null, null))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("PERSON_ACCOUNT_REQUIRED"));
        create("borrow-needs-person", request("BORROW", "10", null, null, null, null))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("PERSON_ACCOUNT_REQUIRED"));
    }

    @Test
    void insufficientFundsAndInvalidReferencesAreRejected() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long person = account(bearer, "Person", "PERSON", null, "0");
        long custom = account(bearer, "Custom", "CUSTOM", null, "0");
        long other = account(otherBearer, "Private", "MONEY", "BANK", "100");
        long expense = category(bearer, "Food", "EXPENSE");
        long income = category(bearer, "Salary", "INCOME");
        long foreignCategory = category(otherBearer, "Private", "EXPENSE");
        create("overdraft", request("EXPENSE", "100.01", bank, null, null, expense))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("INSUFFICIENT_BALANCE"));
        create("overlend", request("LEND", "101", bank, null, person, null))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("INSUFFICIENT_BALANCE"));
        create("wrong-category", request("EXPENSE", "10", bank, null, null, income))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("CATEGORY_TYPE_MISMATCH"));
        create("foreign", request("EXPENSE", "10", other, null, null, expense))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("ACCOUNT_NOT_FOUND"));
        create("foreign-category", request("EXPENSE", "10", bank, null, null, foreignCategory))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_CATEGORY"));
        create("custom", request("EXPENSE", "10", custom, null, null, expense))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_SOURCE_ACCOUNT"));
        create("same", request("TRANSFER", "10", bank, bank, null, null))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("SAME_ACCOUNT_TRANSFER"));
        mvc.perform(patch("/api/v1/categories/" + expense + "/deactivate").header("Authorization", bearer)).andExpect(status().isOk());
        create("inactive-category", request("EXPENSE", "10", bank, null, null, expense))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_CATEGORY"));
        mvc.perform(patch("/api/v1/categories/" + expense + "/activate").header("Authorization", bearer)).andExpect(status().isOk());
        mvc.perform(patch("/api/v1/accounts/" + bank + "/archive").header("Authorization", bearer)).andExpect(status().isOk());
        create("archived", request("EXPENSE", "10", bank, null, null, expense))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("ACCOUNT_ARCHIVED"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_entries", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_transactions", Integer.class)).isZero();
    }

    @Test
    void ordinaryWritesRejectServerManagedTypesWithoutChangingTheLedger() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long expense = category(bearer, "Food", "EXPENSE");
        long id = responseId(create("ordinary", request("EXPENSE", "20", bank, null, null, expense))
                .andExpect(status().isCreated()).andReturn());
        int entriesBefore = jdbc.queryForObject("SELECT COUNT(*) FROM account_entries", Integer.class);
        for (String type : List.of("REPAYMENT_RECEIVED", "REPAYMENT_MADE", "ON_BEHALF", "DEBT_PAYMENT",
                "GROUP_EXPENSE", "GROUP_SETTLEMENT")) {
            Map<String, Object> invalid = request(type, "10", null, null, null, null);
            create("create-" + type, invalid).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("INVALID_TRANSACTION_TYPE"));
            update(id, "update-" + type, invalid).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("INVALID_TRANSACTION_TYPE"));
        }
        assertBalance(bank, "80.00");
        assertThat(jdbc.queryForObject("SELECT revision FROM financial_transactions WHERE id=?", Integer.class, id)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_transactions", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_entries", Integer.class)).isEqualTo(entriesBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transaction_revisions", Integer.class)).isZero();
    }

    @Test
    void previouslyCommittedGenericGroupWriteStillReplaysWithoutWritingAgain() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long category = category(bearer, "Food", "EXPENSE");
        create("original", request("EXPENSE", "20", bank, null, null, category))
                .andExpect(status().isCreated());
        String oldResponse = jdbc.queryForObject("SELECT response_body FROM financial_write_requests WHERE user_id=?",
                String.class, firstUser.getId()).replace("\"type\":\"EXPENSE\"", "\"type\":\"GROUP_EXPENSE\"");
        LegacyPayload payload = new LegacyPayload("CREATE", null, TransactionType.GROUP_EXPENSE,
                new BigDecimal("10.00"), LocalDate.of(2026, 1, 1), null, null, null, null, null, null, null);
        jdbc.update("INSERT INTO financial_write_requests (user_id, key_hash, payload_hash, response_body, "
                        + "format_version, created_at) VALUES (?, ?, ?, ?, 0, CURRENT_TIMESTAMP)",
                firstUser.getId(), sha256("legacy-group"), sha256(mapper.writeValueAsString(payload)), oldResponse);
        int entriesBefore = jdbc.queryForObject("SELECT COUNT(*) FROM account_entries", Integer.class);
        create("legacy-group", request("GROUP_EXPENSE", "10.00", null, null, null, null))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.type").value("GROUP_EXPENSE"));
        create("legacy-group", request("GROUP_EXPENSE", "11.00", null, null, null, null))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_PAYLOAD_MISMATCH"));
        assertBalance(bank, "80.00");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_entries", Integer.class)).isEqualTo(entriesBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_transactions", Integer.class)).isEqualTo(1);
    }

    @Test
    void recoveryFencesUnappliedWritesAndKeepsRecordedKeysOwnerScoped() throws Exception {
        long bank = account(bearer, "Recovery bank", "MONEY", "BANK", "100");
        long category = category(bearer, "Recovery food", "EXPENSE");
        Map<String, Object> body = request("EXPENSE", "10", bank, null, null, category);
        create("committed", body).andExpect(status().isCreated());
        resolve(bearer, "committed").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outcome").value("RECORDED"));
        create("committed", body).andExpect(status().isCreated());
        create("committed", request("EXPENSE", "11", bank, null, null, category))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_PAYLOAD_MISMATCH"));
        resolve(otherBearer, "committed").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outcome").value("NOT_APPLIED"));
        resolve(bearer, "unapplied").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outcome").value("NOT_APPLIED"));
        resolve(bearer, "unapplied").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outcome").value("NOT_APPLIED"));
        create("unapplied", body).andExpect(status().isConflict());
        create("new-key", body).andExpect(status().isCreated());
        assertBalance(bank, "80.00");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_transactions", Integer.class)).isEqualTo(2);
        mvc.perform(post("/api/v1/financial-write-recovery/resolve")
                .header("Idempotency-Key", "unapplied")).andExpect(status().isUnauthorized());
    }

    @Test
    void concurrentRecoveryAndWriteCannotBothSucceedAsNotApplied() throws Exception {
        long bank = account(bearer, "Race bank", "MONEY", "BANK", "100");
        long category = category(bearer, "Race food", "EXPENSE");
        Map<String, Object> body = request("EXPENSE", "10", bank, null, null, category);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<MvcResult> write = executor.submit(() -> {
                start.await();
                return create("recovery-race", body).andReturn();
            });
            Future<MvcResult> recovery = executor.submit(() -> {
                start.await();
                return resolve(bearer, "recovery-race").andReturn();
            });
            start.countDown();
            MvcResult writeResult = write.get(30, TimeUnit.SECONDS);
            MvcResult recoveryResult = recovery.get(30, TimeUnit.SECONDS);
            assertThat(recoveryResult.getResponse().getStatus()).isEqualTo(200);
            String outcome = mapper.readTree(recoveryResult.getResponse().getContentAsString())
                    .path("data").path("outcome").stringValue();
            if (outcome.equals("NOT_APPLIED")) {
                assertThat(writeResult.getResponse().getStatus()).isEqualTo(409);
                assertBalance(bank, "100.00");
            } else {
                assertThat(outcome).isEqualTo("RECORDED");
                assertThat(writeResult.getResponse().getStatus()).isEqualTo(201);
                assertBalance(bank, "90.00");
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void recoveryWaitsForAnInFlightWriteBeforeReportingItsOutcome() throws Exception {
        long bank = account(bearer, "In-flight bank", "MONEY", "BANK", "100");
        long category = category(bearer, "In-flight food", "EXPENSE");
        CountDownLatch posting = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        CountDownLatch checking = new CountDownLatch(1);
        doAnswer(invocation -> {
            AccountEntry result = entries.save(invocation.getArgument(0, AccountEntry.class));
            entries.flush();
            posting.countDown();
            if (!finish.await(20, TimeUnit.SECONDS)) throw new IllegalStateException("Test write timed out");
            return result;
        }).when(entries).saveAndFlush(any(AccountEntry.class));
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<MvcResult> write = executor.submit(() ->
                    create("in-flight", request("EXPENSE", "10", bank, null, null, category)).andReturn());
            assertThat(posting.await(20, TimeUnit.SECONDS)).isTrue();
            Future<MvcResult> recovery = executor.submit(() -> {
                checking.countDown();
                return resolve(bearer, "in-flight").andReturn();
            });
            assertThat(checking.await(10, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> recovery.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            finish.countDown();
            assertThat(write.get(20, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(201);
            MvcResult result = recovery.get(20, TimeUnit.SECONDS);
            assertThat(result.getResponse().getStatus()).isEqualTo(200);
            assertThat(mapper.readTree(result.getResponse().getContentAsString())
                    .path("data").path("outcome").stringValue()).isEqualTo("RECORDED");
            assertBalance(bank, "90.00");
        } finally {
            finish.countDown();
            executor.shutdownNow();
        }
    }

    private ResultActions resolve(String authorization, String key) throws Exception {
        return mvc.perform(post("/api/v1/financial-write-recovery/resolve")
                .header("Authorization", authorization).header("Idempotency-Key", key));
    }

    private record LegacyPayload(String operation, Long transactionId, TransactionType type, BigDecimal amount,
                                 LocalDate transactionDate, Long source, Long destination, Long person, Long category,
                                 LocalDate dueDate, String description, String notes) {}

    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void idempotencyCoversCreateUpdateAndReversal() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long expense = category(bearer, "Food", "EXPENSE");
        Map<String, Object> initial = request("EXPENSE", "20", bank, null, null, expense);
        MvcResult created = create("same-key", initial).andExpect(status().isCreated()).andReturn();
        long id = responseId(created);
        assertThat(responseId(create("same-key", initial).andExpect(status().isCreated()).andReturn())).isEqualTo(id);
        create("same-key", request("EXPENSE", "21", bank, null, null, expense))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_PAYLOAD_MISMATCH"));
        Map<String, Object> edited = request("EXPENSE", "30", bank, null, null, expense);
        update(id, "edit-key", edited).andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(1));
        update(id, "edit-key", edited).andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(1));
        assertBalance(bank, "70.00");
        reverse(id, "reverse-key").andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("REVERSED"));
        reverse(id, "reverse-key").andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("REVERSED"));
        reverse(id, "different-key").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("TRANSACTION_ALREADY_REVERSED"));
        create("same-key", initial).andExpect(status().isCreated()).andExpect(jsonPath("$.data.status").value("POSTED"));
        assertBalance(bank, "100.00");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_transactions", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_entries", Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transaction_revisions", Integer.class)).isEqualTo(2);
    }

    @Test
    void reversalAndCorrectionPreserveAuditAndCannotOverdraw() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "0");
        long income = category(bearer, "Salary", "INCOME");
        long expense = category(bearer, "Food", "EXPENSE");
        long incomeId = responseId(create("income", request("INCOME", "100", null, bank, null, income))
                .andExpect(status().isCreated()).andReturn());
        create("spend", request("EXPENSE", "80", bank, null, null, expense)).andExpect(status().isCreated());
        reverse(incomeId, "reverse-income").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("INSUFFICIENT_BALANCE"));
        update(incomeId, "reduce-income", request("INCOME", "70", null, bank, null, income))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("INSUFFICIENT_BALANCE"));
        assertBalance(bank, "20.00");
        assertThat(jdbc.queryForObject("SELECT status FROM financial_transactions WHERE id = ?", String.class, incomeId)).isEqualTo("POSTED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transaction_revisions", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_entries", Integer.class)).isEqualTo(2);
        mvc.perform(delete(PATH + "/" + incomeId).header("Authorization", bearer)).andExpect(status().isMethodNotAllowed());
    }

    @Test
    void transferCorrectionAndReversalMoveOnlyNetAmountsAndPreserveHistory() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long wallet = account(bearer, "Wallet", "MONEY", "WALLET", "0");
        long other = account(bearer, "Other", "MONEY", "OTHER", "0");
        long id = responseId(create("transfer", request("TRANSFER", "40", bank, wallet, null, null))
                .andExpect(status().isCreated()).andReturn());
        update(id, "move", request("TRANSFER", "25", bank, other, null, null)).andExpect(status().isOk());
        assertBalance(bank, "75");
        assertBalance(wallet, "0");
        assertBalance(other, "25");
        mvc.perform(get(PATH).header("Authorization", bearer).param("accountId", Long.toString(wallet)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1));
        reverse(id, "reverse-transfer").andExpect(status().isOk());
        assertBalance(bank, "100");
        assertBalance(wallet, "0");
        assertBalance(other, "0");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_entries WHERE transaction_id = ?", Integer.class, id)).isEqualTo(8);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transaction_revisions WHERE transaction_id = ?", Integer.class, id)).isEqualTo(2);
    }

    @Test
    void moneyAmountsRetainExactDecimalPrecision() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "0");
        long income = category(bearer, "Income", "INCOME");
        String amount = "99999999999999999.99";
        long id = responseId(create("large", request("INCOME", amount, null, bank, null, income))
                .andExpect(status().isCreated()).andReturn());
        assertThat(jdbc.queryForObject("SELECT amount FROM financial_transactions WHERE id = ?", BigDecimal.class, id))
                .isEqualByComparingTo(amount);
        assertThat(jdbc.queryForObject("SELECT signed_amount FROM account_entries WHERE transaction_id = ?", BigDecimal.class, id))
                .isEqualByComparingTo(amount);
        MvcResult result = mvc.perform(get("/api/v1/accounts/" + bank + "/balance").header("Authorization", bearer))
                .andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getContentAsString()).contains(amount);
    }

    @Test
    void categoryHistoryPreventsTypeChangesAfterCorrection() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long food = category(bearer, "Food", "EXPENSE");
        long other = category(bearer, "Other", "EXPENSE");
        long id = responseId(create("expense", request("EXPENSE", "10", bank, null, null, food))
                .andExpect(status().isCreated()).andReturn());
        update(id, "move-category", request("EXPENSE", "10", bank, null, null, other)).andExpect(status().isOk());
        mvc.perform(put("/api/v1/categories/" + food).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Food\",\"type\":\"INCOME\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("CATEGORY_IN_USE"));
        mvc.perform(patch("/api/v1/categories/" + food + "/deactivate").header("Authorization", bearer)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/categories/" + food).header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.name").value("Food"));
    }

    @Test
    void dependentTransactionsCannotBeEditedOrReversed() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "50");
        long person = account(bearer, "Person", "PERSON", null, "0");
        Map<String, Object> request = request("LEND", "20", bank, null, person, null);
        long id = responseId(create("lend", request).andExpect(status().isCreated()).andReturn());
        jdbc.update("INSERT INTO transaction_dependencies (user_id, transaction_id, dependency_type, reference_key, created_at) VALUES (?, ?, 'REPAYMENT', '1', CURRENT_TIMESTAMP)",
                firstUser.getId(), id);
        update(id, "edit", request).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("TRANSACTION_HAS_DEPENDENCIES"));
        reverse(id, "reverse").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("TRANSACTION_HAS_DEPENDENCIES"));
        assertBalance(bank, "30.00");
        assertBalance(person, "20.00");
    }

        @Test
        void reversalCanCorrectPreviouslyPostedEntriesOnArchivedAccounts() throws Exception {
                long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
                long person = account(bearer, "Person", "PERSON", null, "0");
                Map<String, Object> lend = request("LEND", "20", bank, null, person, null);
                lend.put("dueDate", "2026-03-01");
                MvcResult created = create("lend", lend).andExpect(status().isCreated())
                                .andExpect(jsonPath("$.data.dueDate").value("2026-03-01")).andReturn();
                long id = responseId(created);
                mvc.perform(patch("/api/v1/accounts/" + bank + "/archive").header("Authorization", bearer)).andExpect(status().isOk());
                mvc.perform(patch("/api/v1/accounts/" + person + "/archive").header("Authorization", bearer)).andExpect(status().isOk());
                reverse(id, "undo-archived").andExpect(status().isOk());
                assertBalance(bank, "100");
                assertBalance(person, "0");
        }

    @Test
    void entryFailureRollsBackTransactionAndEarlierEntries() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long person = account(bearer, "Person", "PERSON", null, "0");
        doThrow(new IllegalStateException("Simulated ledger persistence failure")).when(entries).saveAndFlush(argThat(entry ->
                entry != null && entry.getEntryKind() == EntryKind.POST && entry.getSignedAmount().signum() > 0));
        create("rollback", request("LEND", "20", bank, null, person, null)).andExpect(status().isInternalServerError());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_transactions", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_entries", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_write_requests", Integer.class)).isZero();
        assertBalance(bank, "100.00");
        assertBalance(person, "0.00");
    }

        @Test
        void databaseRejectsLedgerEntriesForAnotherUsersAccount() throws Exception {
                long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
                long foreign = account(otherBearer, "Private", "MONEY", "BANK", "100");
                long expense = category(bearer, "Food", "EXPENSE");
                long id = responseId(create("expense", request("EXPENSE", "10", bank, null, null, expense))
                                .andExpect(status().isCreated()).andReturn());
                assertThatThrownBy(() -> jdbc.update("INSERT INTO account_entries (user_id, transaction_id, account_id, signed_amount, revision, entry_kind, created_at) "
                                                + "VALUES (?, ?, ?, -1, 0, 'POST', CURRENT_TIMESTAMP)", firstUser.getId(), id, foreign))
                                .isInstanceOf(DataIntegrityViolationException.class);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_entries WHERE transaction_id = ?", Integer.class, id)).isEqualTo(1);
        }

    @Test
    void correctionFailureRollsBackCompensationAndAudit() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long person = account(bearer, "Person", "PERSON", null, "0");
        long id = responseId(create("lend", request("LEND", "20", bank, null, person, null))
                .andExpect(status().isCreated()).andReturn());
        doThrow(new IllegalStateException("Simulated correction failure")).when(entries).saveAndFlush(argThat(entry ->
                entry != null && entry.getEntryKind() == EntryKind.CORRECTION_POST));
        update(id, "failed-correction", request("LEND", "30", bank, null, person, null))
                .andExpect(status().isInternalServerError());
        assertBalance(bank, "80");
        assertBalance(person, "20");
        assertThat(jdbc.queryForObject("SELECT revision FROM financial_transactions WHERE id = ?", Integer.class, id)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_entries WHERE transaction_id = ?", Integer.class, id)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transaction_revisions WHERE transaction_id = ?", Integer.class, id)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_write_requests", Integer.class)).isEqualTo(1);
    }

    @Test
    void concurrentSpendingCannotOverdraw() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long expense = category(bearer, "Food", "EXPENSE");
        Map<String, Object> request = request("EXPENSE", "80", bank, null, null, expense);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Integer> first = executor.submit(() -> {
                start.await();
                return create("concurrent-1", request).andReturn().getResponse().getStatus();
            });
            Future<Integer> second = executor.submit(() -> {
                start.await();
                return create("concurrent-2", request).andReturn().getResponse().getStatus();
            });
            start.countDown();
            assertThat(List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(201, 409);
            assertBalance(bank, "20.00");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_transactions", Integer.class)).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

        @Test
        void concurrentIdempotentRequestsPostOnlyOnce() throws Exception {
                long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
                long expense = category(bearer, "Food", "EXPENSE");
                Map<String, Object> request = request("EXPENSE", "80", bank, null, null, expense);
                ExecutorService executor = Executors.newFixedThreadPool(2);
                CountDownLatch start = new CountDownLatch(1);
                try {
                        Future<MvcResult> first = executor.submit(() -> {
                                start.await();
                                return create("same-request", request).andReturn();
                        });
                        Future<MvcResult> second = executor.submit(() -> {
                                start.await();
                                return create("same-request", request).andReturn();
                        });
                        start.countDown();
                        MvcResult firstResult = first.get(20, TimeUnit.SECONDS);
                        MvcResult secondResult = second.get(20, TimeUnit.SECONDS);
                        assertThat(firstResult.getResponse().getStatus()).isEqualTo(201);
                        assertThat(secondResult.getResponse().getStatus()).isEqualTo(201);
                        assertThat(responseId(firstResult)).isEqualTo(responseId(secondResult));
                        assertBalance(bank, "20");
                        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_transactions", Integer.class)).isEqualTo(1);
                        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_entries", Integer.class)).isEqualTo(1);
                } finally {
                        executor.shutdownNow();
                }
        }

    @Test
    void filtersPaginationAndUserIsolationWork() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long wallet = account(bearer, "Wallet", "MONEY", "WALLET", "0");
        long expense = category(bearer, "Food", "EXPENSE");
        Map<String, Object> first = request("EXPENSE", "10", bank, null, null, expense);
        first.put("description", "Coffee 100%");
        first.put("transactionDate", "2026-01-02");
        long firstId = responseId(create("one", first).andExpect(status().isCreated()).andReturn());
        Map<String, Object> transfer = request("TRANSFER", "20", bank, wallet, null, null);
        transfer.put("transactionDate", "2026-01-03");
        create("two", transfer).andExpect(status().isCreated());
        mvc.perform(get(PATH).header("Authorization", bearer).param("accountId", Long.toString(bank))
                        .param("fromDate", "2026-01-01").param("toDate", "2026-01-03")
                        .param("minAmount", "10").param("maxAmount", "20")
                        .param("sortBy", "transactionDate").param("sortDirection", "asc").param("size", "1").param("page", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.items[0].type").value("TRANSFER"));
        mvc.perform(get(PATH).header("Authorization", bearer).param("categoryId", Long.toString(expense))
                        .param("type", "EXPENSE").param("search", "%"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1));
        mvc.perform(get(PATH + "/recent").header("Authorization", bearer).param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items[0].type").value("TRANSFER"));
        mvc.perform(get(PATH).header("Authorization", bearer).param("sortBy", "user.passwordHash"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(PATH + "/" + firstId).header("Authorization", otherBearer)).andExpect(status().isNotFound());
        mvc.perform(post(PATH + "/" + firstId + "/reverse").header("Authorization", otherBearer).header("Idempotency-Key", "foreign"))
                .andExpect(status().isNotFound());
        mvc.perform(get(PATH).header("Authorization", otherBearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(0));
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
    }

    @Test
    void validatesAmountsKeysAndUnacceptedFields() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long expense = category(bearer, "Food", "EXPENSE");
        create("zero", request("EXPENSE", "0", bank, null, null, expense)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_TRANSACTION_AMOUNT"));
        create("fraction", request("EXPENSE", "0.001", bank, null, null, expense)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_TRANSACTION_AMOUNT"));
        create("type", request("INVALID", "1", bank, null, null, expense)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_TRANSACTION_TYPE"));
        Map<String, Object> body = request("EXPENSE", "1", bank, null, null, expense);
        body.put("userId", secondUser.getId());
        create("foreign-field", body).andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.userId").isNotEmpty());
        body.remove("userId");
        mvc.perform(post(PATH).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(body))).andExpect(status().isBadRequest());
    }

    private Map<String, Object> request(String type, String amount, Long source, Long destination, Long person, Long category) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("type", type);
        request.put("amount", new BigDecimal(amount));
        request.put("transactionDate", "2026-01-01");
        if (source != null) request.put("sourceAccountId", source);
        if (destination != null) request.put("destinationAccountId", destination);
        if (person != null) request.put("personAccountId", person);
        if (category != null) request.put("categoryId", category);
        return request;
    }

    private ResultActions create(String key, Map<String, Object> request) throws Exception {
        return mvc.perform(post(PATH).header("Authorization", bearer).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request)));
    }

    private ResultActions update(long id, String key, Map<String, Object> request) throws Exception {
        return mvc.perform(put(PATH + "/" + id).header("Authorization", bearer).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request)));
    }

    private ResultActions reverse(long id, String key) throws Exception {
        return mvc.perform(post(PATH + "/" + id + "/reverse").header("Authorization", bearer).header("Idempotency-Key", key));
    }

    private long account(String authorization, String name, String group, String type, String balance) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("accountGroup", group);
        if (type != null) body.put("accountType", type);
        body.put("openingBalance", new BigDecimal(balance));
        MvcResult result = mvc.perform(post("/api/v1/accounts").header("Authorization", authorization)
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)))
                .andExpect(status().isCreated()).andReturn();
        return responseId(result);
    }

    private long category(String authorization, String name, String type) throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/categories").header("Authorization", authorization)
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of("name", name, "type", type))))
                .andExpect(status().isCreated()).andReturn();
        return responseId(result);
    }

    private long responseId(MvcResult result) throws Exception {
        return mapper.readTree(result.getResponse().getContentAsString()).path("data").path("id").asLong();
    }

    private void assertBalance(long accountId, String expected) throws Exception {
        MvcResult result = mvc.perform(get("/api/v1/accounts/" + accountId + "/balance").header("Authorization", bearer))
                .andExpect(status().isOk()).andReturn();
        BigDecimal actual = new BigDecimal(mapper.readTree(result.getResponse().getContentAsString()).path("data").path("balance").asText());
        assertThat(actual).isEqualByComparingTo(expected);
    }

    private User createUser(String mobileNumber) {
        User user = new User();
        user.setMobileNumber(mobileNumber);
        user.setPasswordHash(passwords.encode("StrongPassword123"));
        user.setMobileVerified(true);
        user.setStatus("ACTIVE");
        user.setCreatedAt(Instant.now());
        user.setUpdatedAt(Instant.now());
        return users.saveAndFlush(user);
    }

    private void cleanFinancialData() {
        jdbc.update("DELETE FROM transaction_dependencies");
        jdbc.update("DELETE FROM financial_transaction_categories");
        jdbc.update("DELETE FROM transaction_revisions");
        jdbc.update("DELETE FROM account_entries");
        jdbc.update("DELETE FROM financial_write_requests");
        jdbc.update("DELETE FROM financial_transactions");
    }
}