package com.moneymanager.repayment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.ArgumentMatchers.any;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moneymanager.security.JwtService;
import com.moneymanager.repayment.repository.RepaymentRepository;
import com.moneymanager.transaction.entity.TransactionType;
import com.moneymanager.transaction.repository.AccountEntryRepository;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RepaymentTests {
    private static final String REPAYMENTS = "/api/v1/repayments";
    private static final String TRANSACTIONS = "/api/v1/transactions";
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwords;
    @Autowired private JwtService jwt;
    @MockitoSpyBean private AccountEntryRepository entries;
        @MockitoSpyBean private RepaymentRepository repaymentRepository;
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
    void scenarioProducesCorrectBalancesAndLoanStatuses() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "50000");
        long rahul = account(bearer, "Rahul", "PERSON", null, "0");
        long amit = account(bearer, "Amit", "PERSON", null, "0");
        long expenseCategory = category(bearer, "Food", "EXPENSE");
        long lend = loan(bearer, "lend", "LEND", "10000", bank, rahul, "2020-01-01");
        long borrow = loan(bearer, "borrow", "BORROW", "20000", bank, amit, "2100-01-01");
        transaction(bearer, "expense", transactionRequest("EXPENSE", "5000", bank, null, null, expenseCategory))
                .andExpect(status().isCreated());
        MvcResult received = repay(bearer, "received", repaymentRequest(lend, "3000", bank)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.type").value("REPAYMENT_RECEIVED")).andReturn();
        repay(bearer, "made", repaymentRequest(borrow, "5000", bank)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.type").value("REPAYMENT_MADE"));
        assertBalance(bank, "53000");
        assertBalance(rahul, "7000");
        assertBalance(amit, "-15000");
        long repaymentId = id(received);
        mvc.perform(get(REPAYMENTS + "/" + repaymentId).header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.originalTransactionId").value(lend));
        mvc.perform(get(TRANSACTIONS + "/" + lend + "/repayments").header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1));
        mvc.perform(get(REPAYMENTS).header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2));
        mvc.perform(get(REPAYMENTS + "/outstanding").header("Authorization", bearer)
                        .param("type", "LEND").param("personAccountId", Long.toString(rahul))
                        .param("status", "PARTIALLY_REPAID").param("dueDate", "2020-01-01").param("overdue", "true"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.items[0].originalAmount").value(10000))
                .andExpect(jsonPath("$.data.items[0].totalRepaid").value(3000))
                .andExpect(jsonPath("$.data.items[0].remainingAmount").value(7000))
                .andExpect(jsonPath("$.data.items[0].personAccountId").value(rahul))
                .andExpect(jsonPath("$.data.items[0].personAccountName").value("Rahul"))
                .andExpect(jsonPath("$.data.items[0].transactionDate").value("2026-01-01"))
                .andExpect(jsonPath("$.data.items[0].overdue").value(true));
        mvc.perform(get(REPAYMENTS + "/outstanding").header("Authorization", bearer).param("overdue", "false"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.items[0].originalTransactionId").value(borrow));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_entries", Integer.class)).isEqualTo(9);
    }

    @Test
    void multiplePartialAndFullRepaymentsPreventOverpayment() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long person = account(bearer, "Person", "PERSON", null, "0");
        long lend = loan(bearer, "loan", "LEND", "100", bank, person, null);
        mvc.perform(get(REPAYMENTS + "/outstanding").header("Authorization", bearer).param("status", "ACTIVE"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1));
        repay(bearer, "part-1", repaymentRequest(lend, "30", bank)).andExpect(status().isCreated());
        repay(bearer, "too-much", repaymentRequest(lend, "70.01", bank)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("REPAYMENT_EXCEEDS_OUTSTANDING"));
        repay(bearer, "part-2", repaymentRequest(lend, "20", bank)).andExpect(status().isCreated());
        repay(bearer, "part-3", repaymentRequest(lend, "50", bank)).andExpect(status().isCreated());
        repay(bearer, "extra", repaymentRequest(lend, "1", bank)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("LOAN_ALREADY_SETTLED"));
        assertBalance(bank, "100");
        assertBalance(person, "0");
        mvc.perform(get(REPAYMENTS + "/outstanding").header("Authorization", bearer).param("status", "FULLY_REPAID"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.items[0].totalRepaid").value(100))
                .andExpect(jsonPath("$.data.items[0].remainingAmount").value(0));
        mvc.perform(get(TRANSACTIONS + "/" + lend + "/repayments").header("Authorization", bearer).param("size", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(3))
                .andExpect(jsonPath("$.data.totalPages").value(2));
    }

    @Test
    void repaymentsCanUseAnotherOwnedMoneyAccount() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long wallet = account(bearer, "Wallet", "MONEY", "WALLET", "0");
        long person = account(bearer, "Person", "PERSON", null, "0");
        long lend = loan(bearer, "lend", "LEND", "40", bank, person, null);
        repay(bearer, "receive-wallet", repaymentRequest(lend, "30", wallet)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.accountId").value(wallet));
        assertBalance(bank, "60");
        assertBalance(wallet, "30");
        assertBalance(person, "10");
        long borrow = loan(bearer, "borrow", "BORROW", "20", wallet, person, null);
        repay(bearer, "pay-bank", repaymentRequest(borrow, "15", bank)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.accountId").value(bank));
        assertBalance(bank, "45");
        assertBalance(wallet, "50");
        assertBalance(person, "5");
    }

    @Test
    void overdueFilterIncludesUndatedAndSettledLoansOnlyWhenFalse() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long person = account(bearer, "Person", "PERSON", null, "0");
        long past = loan(bearer, "past", "LEND", "30", bank, person, "2020-01-01");
        loan(bearer, "undated", "LEND", "20", bank, person, null);
        mvc.perform(get(REPAYMENTS + "/outstanding").header("Authorization", bearer).param("overdue", "true"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1));
        repay(bearer, "settle", repaymentRequest(past, "30", bank)).andExpect(status().isCreated());
        mvc.perform(get(REPAYMENTS + "/outstanding").header("Authorization", bearer).param("overdue", "true"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(0));
        mvc.perform(get(REPAYMENTS + "/outstanding").header("Authorization", bearer).param("overdue", "false"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(2));
    }

    @Test
    void concurrentRepaymentsCannotOverpay() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long person = account(bearer, "Person", "PERSON", null, "0");
        long lend = loan(bearer, "loan", "LEND", "100", bank, person, null);
        Map<String, Object> request = repaymentRequest(lend, "70", bank);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Integer> first = executor.submit(() -> {
                start.await();
                return repay(bearer, "concurrent-1", request).andReturn().getResponse().getStatus();
            });
            Future<Integer> second = executor.submit(() -> {
                start.await();
                return repay(bearer, "concurrent-2", request).andReturn().getResponse().getStatus();
            });
            start.countDown();
            assertThat(List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(201, 409);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM repayments", Integer.class)).isEqualTo(1);
            assertBalance(bank, "70");
            assertBalance(person, "30");
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void retriesReturnTheSameRepaymentAndKeysCannotBeReused() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long person = account(bearer, "Person", "PERSON", null, "0");
        long lend = loan(bearer, "loan", "LEND", "100", bank, person, null);
        Map<String, Object> request = repaymentRequest(lend, "100", bank);
        long first = id(repay(bearer, "repayment", request).andExpect(status().isCreated()).andReturn());
        long second = id(repay(bearer, "repayment", request).andExpect(status().isCreated()).andReturn());
        assertThat(first).isEqualTo(second);
        repay(bearer, "repayment", repaymentRequest(lend, "50", bank)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("DUPLICATE_REPAYMENT_REQUEST"));
        repay(bearer, "loan", request).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("DUPLICATE_REPAYMENT_REQUEST"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM repayments", Integer.class)).isEqualTo(1);
        assertBalance(bank, "100");
    }

        @Test
        void simultaneousRetriesWithSameKeyCreateOneRepayment() throws Exception {
                long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
                long person = account(bearer, "Person", "PERSON", null, "0");
                long loan = loan(bearer, "loan", "LEND", "100", bank, person, null);
                Map<String, Object> request = repaymentRequest(loan, "100", bank);
                ExecutorService executor = Executors.newFixedThreadPool(2);
                CountDownLatch start = new CountDownLatch(1);
                try {
                        Future<MvcResult> first = executor.submit(() -> {
                                start.await();
                                return repay(bearer, "same", request).andReturn();
                        });
                        Future<MvcResult> second = executor.submit(() -> {
                                start.await();
                                return repay(bearer, "same", request).andReturn();
                        });
                        start.countDown();
                        MvcResult firstResult = first.get(20, TimeUnit.SECONDS);
                        MvcResult secondResult = second.get(20, TimeUnit.SECONDS);
                        assertThat(firstResult.getResponse().getStatus()).isEqualTo(201);
                        assertThat(secondResult.getResponse().getStatus()).isEqualTo(201);
                        assertThat(id(firstResult)).isEqualTo(id(secondResult));
                        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM repayments", Integer.class)).isEqualTo(1);
                        assertBalance(bank, "100");
                        assertBalance(person, "0");
                } finally {
                        executor.shutdownNow();
                }
        }

        @Test
        void concurrentRepaymentAndReversalCannotBothSucceed() throws Exception {
                long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
                long person = account(bearer, "Person", "PERSON", null, "0");
                long loan = loan(bearer, "loan", "LEND", "100", bank, person, null);
                ExecutorService executor = Executors.newFixedThreadPool(2);
                CountDownLatch start = new CountDownLatch(1);
                try {
                        Future<Integer> repayment = executor.submit(() -> {
                                start.await();
                                return repay(bearer, "payment", repaymentRequest(loan, "30", bank)).andReturn().getResponse().getStatus();
                        });
                        Future<Integer> reversal = executor.submit(() -> {
                                start.await();
                                return mvc.perform(post(TRANSACTIONS + "/" + loan + "/reverse").header("Authorization", bearer)
                                                .header("Idempotency-Key", "reversal")).andReturn().getResponse().getStatus();
                        });
                        start.countDown();
                        int paymentStatus = repayment.get(20, TimeUnit.SECONDS);
                        int reversalStatus = reversal.get(20, TimeUnit.SECONDS);
                        assertThat((paymentStatus == 201 && reversalStatus == 409) || (paymentStatus == 409 && reversalStatus == 200)).isTrue();
                        if (paymentStatus == 201) {
                                assertBalance(bank, "30");
                                assertBalance(person, "70");
                        } else {
                                assertBalance(bank, "100");
                                assertBalance(person, "0");
                        }
                } finally {
                        executor.shutdownNow();
                }
        }

    @Test
    void rejectsInvalidLoansAccountsAndClientDirection() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long person = account(bearer, "Person", "PERSON", null, "0");
        long otherBank = account(otherBearer, "Foreign", "MONEY", "BANK", "100");
        long expense = category(bearer, "Food", "EXPENSE");
        long loan = loan(bearer, "loan", "LEND", "20", bank, person, null);
        long nonLoan = id(transaction(bearer, "expense", transactionRequest("EXPENSE", "1", bank, null, null, expense))
                .andExpect(status().isCreated()).andReturn());
        repay(bearer, "missing", repaymentRequest(999999, "1", bank)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("ORIGINAL_TRANSACTION_NOT_FOUND"));
        repay(otherBearer, "foreign-loan", repaymentRequest(loan, "1", otherBank)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("ORIGINAL_TRANSACTION_NOT_FOUND"));
        repay(bearer, "not-loan", repaymentRequest(nonLoan, "1", bank)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_REPAYMENT_TRANSACTION"));
        repay(bearer, "foreign-account", repaymentRequest(loan, "1", otherBank)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("REPAYMENT_ACCOUNT_INVALID"));
        repay(bearer, "person-account", repaymentRequest(loan, "1", person)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("REPAYMENT_ACCOUNT_INVALID"));
        Map<String, Object> untrusted = repaymentRequest(loan, "1", bank);
        untrusted.put("type", "REPAYMENT_MADE");
        repay(bearer, "bad-direction", untrusted).andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.type").isNotEmpty());
        transaction(bearer, "direct-repayment", transactionRequest("REPAYMENT_RECEIVED", "1", null, bank, person, null))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_TRANSACTION_TYPE"));
        repay(bearer, "zero", repaymentRequest(loan, "0", bank)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("REPAYMENT_AMOUNT_INVALID"));
        mvc.perform(patch("/api/v1/accounts/" + bank + "/archive").header("Authorization", bearer)).andExpect(status().isOk());
        repay(bearer, "archived", repaymentRequest(loan, "1", bank)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("REPAYMENT_ACCOUNT_INVALID"));
    }

    @Test
    void reversedOriginalAndChildCorrectionsAreRejected() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long person = account(bearer, "Person", "PERSON", null, "0");
        long reversed = loan(bearer, "reversed", "LEND", "20", bank, person, null);
        mvc.perform(post(TRANSACTIONS + "/" + reversed + "/reverse").header("Authorization", bearer)
                        .header("Idempotency-Key", "reverse-original")).andExpect(status().isOk());
        repay(bearer, "reversed-repayment", repaymentRequest(reversed, "1", bank)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("LOAN_ALREADY_REVERSED"));
        long loan = loan(bearer, "loan", "LEND", "20", bank, person, null);
        MvcResult repayment = repay(bearer, "repayment", repaymentRequest(loan, "5", bank)).andExpect(status().isCreated()).andReturn();
        long child = mapper.readTree(repayment.getResponse().getContentAsString()).path("data").path("repaymentTransactionId").asLong();
        mvc.perform(post(TRANSACTIONS + "/" + loan + "/reverse").header("Authorization", bearer)
                        .header("Idempotency-Key", "reverse-dependent")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("TRANSACTION_HAS_DEPENDENCIES"));
        mvc.perform(post(TRANSACTIONS + "/" + child + "/reverse").header("Authorization", bearer)
                        .header("Idempotency-Key", "reverse-child")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("TRANSACTION_HAS_DEPENDENCIES"));
        mvc.perform(put(TRANSACTIONS + "/" + child).header("Authorization", bearer).header("Idempotency-Key", "edit-child")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(transactionRequest("INCOME", "5", null, bank, null, category(bearer, "Income", "INCOME")))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("TRANSACTION_HAS_DEPENDENCIES"));
        mvc.perform(get(REPAYMENTS + "/outstanding").header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1));
    }

    @Test
    void repaymentMadeCannotOverdrawMoneyAccount() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "0");
        long person = account(bearer, "Person", "PERSON", null, "0");
        long loan = loan(bearer, "borrow", "BORROW", "100", bank, person, null);
        long expense = category(bearer, "Food", "EXPENSE");
        transaction(bearer, "spend", transactionRequest("EXPENSE", "90", bank, null, null, expense)).andExpect(status().isCreated());
        repay(bearer, "overdraw", repaymentRequest(loan, "20", bank)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("INSUFFICIENT_BALANCE"));
        assertBalance(bank, "10");
        assertBalance(person, "-100");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM repayments", Integer.class)).isZero();
    }

    @Test
    void partialLedgerFailureRollsBackRepaymentAndDependencies() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long person = account(bearer, "Person", "PERSON", null, "0");
        long loan = loan(bearer, "loan", "LEND", "20", bank, person, null);
        doThrow(new IllegalStateException("Simulated ledger failure")).when(entries).saveAndFlush(argThat(entry ->
                entry != null && entry.getTransaction().getType() == TransactionType.REPAYMENT_RECEIVED
                        && entry.getSignedAmount().signum() < 0));
        repay(bearer, "fail", repaymentRequest(loan, "5", bank)).andExpect(status().isInternalServerError());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM repayments", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_transactions", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_entries", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM transaction_dependencies", Integer.class)).isZero();
        assertBalance(bank, "80");
        assertBalance(person, "20");
    }

        @Test
        void repaymentRecordFailureRollsBackPostedLedgerAndAllowsRetry() throws Exception {
                long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
                long person = account(bearer, "Person", "PERSON", null, "0");
                long loan = loan(bearer, "loan", "LEND", "20", bank, person, null);
                doThrow(new IllegalStateException("Simulated repayment persistence failure"))
                                .when(repaymentRepository).saveAndFlush(any());
                Map<String, Object> request = repaymentRequest(loan, "5", bank);
                repay(bearer, "retry", request).andExpect(status().isInternalServerError());
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM repayments", Integer.class)).isZero();
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_transactions", Integer.class)).isEqualTo(1);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_entries", Integer.class)).isEqualTo(2);
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_write_requests", Integer.class)).isEqualTo(1);
                assertBalance(bank, "80");
                assertBalance(person, "20");
                reset(repaymentRepository);
                repay(bearer, "retry", request).andExpect(status().isCreated());
                assertBalance(bank, "85");
                assertBalance(person, "15");
        }

    @Test
    void repaymentQueriesAreUserScopedAndRequireAuthentication() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long person = account(bearer, "Person", "PERSON", null, "0");
        long loan = loan(bearer, "loan", "LEND", "20", bank, person, null);
        long repayment = id(repay(bearer, "repayment", repaymentRequest(loan, "5", bank)).andExpect(status().isCreated()).andReturn());
        mvc.perform(get(REPAYMENTS + "/" + repayment).header("Authorization", otherBearer)).andExpect(status().isNotFound());
        mvc.perform(get(TRANSACTIONS + "/" + loan + "/repayments").header("Authorization", otherBearer))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("ORIGINAL_TRANSACTION_NOT_FOUND"));
        mvc.perform(get(REPAYMENTS + "/outstanding").header("Authorization", otherBearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(0));
        mvc.perform(get(REPAYMENTS).header("Authorization", otherBearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(0));
        mvc.perform(get(REPAYMENTS)).andExpect(status().isUnauthorized());
        mvc.perform(post(REPAYMENTS).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }

    private long loan(String authorization, String key, String type, String amount, long bank, long person, String dueDate) throws Exception {
        Map<String, Object> request = transactionRequest(type, amount, type.equals("LEND") ? bank : null,
                type.equals("BORROW") ? bank : null, person, null);
        if (dueDate != null) request.put("dueDate", dueDate);
        return id(transaction(authorization, key, request).andExpect(status().isCreated()).andReturn());
    }

    private Map<String, Object> transactionRequest(String type, String amount, Long source, Long destination, Long person, Long category) {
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

    private Map<String, Object> repaymentRequest(long originalId, String amount, long accountId) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("originalTransactionId", originalId);
        request.put("amount", new BigDecimal(amount));
        request.put("accountId", accountId);
        request.put("transactionDate", "2026-11-28");
        request.put("description", "Partial repayment");
        return request;
    }

    private ResultActions repay(String authorization, String key, Map<String, Object> request) throws Exception {
        return mvc.perform(post(REPAYMENTS).header("Authorization", authorization).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request)));
    }

    private ResultActions transaction(String authorization, String key, Map<String, Object> request) throws Exception {
        return mvc.perform(post(TRANSACTIONS).header("Authorization", authorization).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request)));
    }

    private long account(String authorization, String name, String group, String type, String balance) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("accountGroup", group);
        if (type != null) body.put("accountType", type);
        body.put("openingBalance", new BigDecimal(balance));
        return id(mvc.perform(post("/api/v1/accounts").header("Authorization", authorization)
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)))
                .andExpect(status().isCreated()).andReturn());
    }

    private long category(String authorization, String name, String type) throws Exception {
        return id(mvc.perform(post("/api/v1/categories").header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("name", name, "type", type))))
                .andExpect(status().isCreated()).andReturn());
    }

    private long id(MvcResult result) throws Exception {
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
        jdbc.update("DELETE FROM repayments");
        jdbc.update("DELETE FROM transaction_dependencies");
        jdbc.update("DELETE FROM financial_transaction_categories");
        jdbc.update("DELETE FROM transaction_revisions");
        jdbc.update("DELETE FROM account_entries");
        jdbc.update("DELETE FROM financial_write_requests");
        jdbc.update("DELETE FROM financial_transactions");
    }
}