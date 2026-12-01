package com.moneymanager.dashboard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moneymanager.security.JwtService;
import com.moneymanager.account.service.LedgerBalanceService;
import com.moneymanager.transaction.repository.AccountEntryRepository;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import jakarta.persistence.EntityManagerFactory;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(DashboardTests.FixedClockConfig.class)
class DashboardTests {
    private static final String DASHBOARD = "/api/v1/dashboard";
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwords;
    @Autowired private JwtService jwt;
    @Autowired private EntityManagerFactory entityManagerFactory;
    @MockitoSpyBean private AccountEntryRepository entries;
        @MockitoSpyBean private LedgerBalanceService ledgerBalances;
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
        User firstUser = createUser("+919876543210");
        User secondUser = createUser("+919876543211");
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
    void emptyDashboardReturnsZeroAndRequiresAuthentication() throws Exception {
        mvc.perform(get(DASHBOARD + "/summary").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalAvailableMoney").value(0))
                .andExpect(jsonPath("$.data.totalReceivable").value(0))
                .andExpect(jsonPath("$.data.totalPayable").value(0))
                .andExpect(jsonPath("$.data.netFinancialPosition").value(0))
                .andExpect(jsonPath("$.data.currentPeriodIncome").value(0))
                .andExpect(jsonPath("$.data.currentPeriodExpenses").value(0))
                .andExpect(jsonPath("$.data.year").value(2026)).andExpect(jsonPath("$.data.month").value(3));
        mvc.perform(get(DASHBOARD + "/accounts").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.moneyAccounts").isEmpty()).andExpect(jsonPath("$.data.personAccounts").isEmpty());
        mvc.perform(get(DASHBOARD + "/recent-transactions").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(get(DASHBOARD + "/monthly-summary").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.year").value(2026)).andExpect(jsonPath("$.data.month").value(3))
                .andExpect(jsonPath("$.data.income").value(0)).andExpect(jsonPath("$.data.expenses").value(0));
        mvc.perform(get(DASHBOARD + "/outstanding").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalMoneyLent").value(0)).andExpect(jsonPath("$.data.currentPayable").value(0));
        for (String endpoint : List.of("/summary", "/accounts", "/recent-transactions", "/monthly-summary", "/outstanding")) {
            mvc.perform(get(DASHBOARD + endpoint)).andExpect(status().isUnauthorized());
        }
    }

    @Test
    void dashboardMatchesLedgerAndLoanRepaymentTotals() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "50000");
        long wallet = account(bearer, "Wallet", "MONEY", "WALLET", "0");
        long rahul = account(bearer, "Rahul", "PERSON", null, "0");
        long amit = account(bearer, "Amit", "PERSON", null, "0");
        account(bearer, "Opening receivable", "PERSON", null, "2000");
        account(bearer, "Opening payable", "PERSON", null, "-2500");
        account(bearer, "Tracker", "CUSTOM", null, "0");
        long expense = category(bearer, "Food", "EXPENSE");
        long income = category(bearer, "Salary", "INCOME");
        long lend = transaction(bearer, "lend", request("LEND", "10000", "2026-03-01", bank, null, rahul, null));
        long borrow = transaction(bearer, "borrow", request("BORROW", "20000", "2026-03-01", null, bank, amit, null));
        transaction(bearer, "expense", request("EXPENSE", "5000", "2026-03-01", bank, null, null, expense));
        transaction(bearer, "income", request("INCOME", "4000", "2026-03-01", null, bank, null, income));
        transaction(bearer, "transfer", request("TRANSFER", "1000", "2026-03-01", bank, wallet, null, null));
        repay("received", lend, "3000", bank);
        repay("paid", borrow, "5000", bank);
        mvc.perform(patch("/api/v1/accounts/" + wallet + "/archive").header("Authorization", bearer)).andExpect(status().isOk());
        long otherBank = account(otherBearer, "Other user's bank", "MONEY", "BANK", "999999");
        long otherPerson = account(otherBearer, "Other person", "PERSON", null, "0");
        long otherIncome = category(otherBearer, "Other salary", "INCOME");
        transaction(otherBearer, "other-income", request("INCOME", "123", "2026-03-01", null, otherBank, null, otherIncome));
        transaction(otherBearer, "other-lend", request("LEND", "111", "2026-03-01", otherBank, null, otherPerson, null));
        mvc.perform(get(DASHBOARD + "/summary").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalAvailableMoney").value(57000))
                .andExpect(jsonPath("$.data.totalReceivable").value(9000))
                .andExpect(jsonPath("$.data.totalPayable").value(17500))
                .andExpect(jsonPath("$.data.netFinancialPosition").value(48500))
                .andExpect(jsonPath("$.data.currentPeriodIncome").value(4000))
                .andExpect(jsonPath("$.data.currentPeriodExpenses").value(5000));
        mvc.perform(get(DASHBOARD + "/outstanding").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalMoneyLent").value(10000))
                .andExpect(jsonPath("$.data.totalMoneyBorrowed").value(20000))
                .andExpect(jsonPath("$.data.totalReceivedThroughRepayments").value(3000))
                .andExpect(jsonPath("$.data.totalAmountRepaid").value(5000))
                .andExpect(jsonPath("$.data.currentReceivable").value(7000))
                .andExpect(jsonPath("$.data.currentPayable").value(15000));
        MvcResult accountsResult = mvc.perform(get(DASHBOARD + "/accounts").header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.moneyAccounts.length()").value(2))
                .andExpect(jsonPath("$.data.personAccounts.length()").value(4)).andReturn();
        JsonNode accounts = mapper.readTree(accountsResult.getResponse().getContentAsString()).path("data");
        for (JsonNode account : accounts.path("moneyAccounts")) compareBalanceWithAccountApi(account);
        for (JsonNode account : accounts.path("personAccounts")) compareBalanceWithAccountApi(account);
        MvcResult recent = mvc.perform(get(DASHBOARD + "/recent-transactions").header("Authorization", bearer))
                .andExpect(status().isOk()).andReturn();
        JsonNode recentTransactions = mapper.readTree(recent.getResponse().getContentAsString()).path("data");
        JsonNode loan = null;
        for (JsonNode item : recentTransactions) {
            if (item.path("id").asLong() == lend) loan = item;
        }
        assertThat(loan).isNotNull();
        assertThat(loan.path("accountName").asText()).isEqualTo("Bank");
        assertThat(loan.path("personName").asText()).isEqualTo("Rahul");
        mvc.perform(get(DASHBOARD + "/summary").header("Authorization", otherBearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalAvailableMoney").value(1000011))
                .andExpect(jsonPath("$.data.totalReceivable").value(111))
                .andExpect(jsonPath("$.data.currentPeriodIncome").value(123));
        mvc.perform(get(DASHBOARD + "/outstanding").header("Authorization", otherBearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalMoneyLent").value(111));
    }

    @Test
    void monthlyTotalsUseTransactionDatesAndExcludeNonIncomeExpenseAndReversed() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "1000");
        long wallet = account(bearer, "Wallet", "MONEY", "WALLET", "0");
        long person = account(bearer, "Person", "PERSON", null, "0");
        long expense = category(bearer, "Food", "EXPENSE");
        long income = category(bearer, "Salary", "INCOME");
        transaction(bearer, "jan", request("INCOME", "1000", "2024-01-31", null, bank, null, income));
        transaction(bearer, "feb-income", request("INCOME", "200", "2024-02-29", null, bank, null, income));
        long corrected = transaction(bearer, "feb-expense", request("EXPENSE", "30", "2024-02-28", bank, null, null, expense));
        long reversed = transaction(bearer, "reverse-expense", request("EXPENSE", "100", "2024-02-15", bank, null, null, expense));
        transaction(bearer, "mar-income", request("INCOME", "500", "2024-03-01", null, bank, null, income));
        transaction(bearer, "mar-expense", request("EXPENSE", "20", "2024-03-01", bank, null, null, expense));
        transaction(bearer, "transfer", request("TRANSFER", "5", "2024-02-29", bank, wallet, null, null));
        long lend = transaction(bearer, "lend", request("LEND", "10", "2024-02-29", bank, null, person, null));
        repay("repay", lend, "5", bank);
        mvc.perform(put("/api/v1/transactions/" + corrected).header("Authorization", bearer).header("Idempotency-Key", "edit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(request("EXPENSE", "40", "2024-03-01", bank, null, null, expense))))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/transactions/" + reversed + "/reverse").header("Authorization", bearer)
                        .header("Idempotency-Key", "reverse")).andExpect(status().isOk());
        mvc.perform(get(DASHBOARD + "/monthly-summary").header("Authorization", bearer).param("year", "2024").param("month", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.income").value(200))
                .andExpect(jsonPath("$.data.expenses").value(0));
        mvc.perform(get(DASHBOARD + "/monthly-summary").header("Authorization", bearer).param("year", "2024").param("month", "3"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.income").value(500))
                .andExpect(jsonPath("$.data.expenses").value(60));
    }

    @Test
    void personBalancesAreNetWhileOutstandingShowsSeparateLoans() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
        long person = account(bearer, "Person", "PERSON", null, "0");
        transaction(bearer, "lend", request("LEND", "100", "2026-03-01", bank, null, person, null));
        transaction(bearer, "borrow", request("BORROW", "100", "2026-03-01", null, bank, person, null));
        long reversed = transaction(bearer, "reversed", request("LEND", "10", "2026-03-01", bank, null, person, null));
        mvc.perform(post("/api/v1/transactions/" + reversed + "/reverse").header("Authorization", bearer)
                        .header("Idempotency-Key", "reverse")).andExpect(status().isOk());
        mvc.perform(get(DASHBOARD + "/summary").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalReceivable").value(0))
                .andExpect(jsonPath("$.data.totalPayable").value(0));
        mvc.perform(get(DASHBOARD + "/outstanding").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalMoneyLent").value(100))
                .andExpect(jsonPath("$.data.totalMoneyBorrowed").value(100))
                .andExpect(jsonPath("$.data.currentReceivable").value(100))
                .andExpect(jsonPath("$.data.currentPayable").value(100));
    }

    @Test
    void dashboardRetainsExactLargeBalances() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "99999999999999999.99");
        long income = category(bearer, "Salary", "INCOME");
        transaction(bearer, "cent", request("INCOME", "0.01", "2026-03-01", null, bank, null, income));
        MvcResult result = mvc.perform(get(DASHBOARD + "/summary").header("Authorization", bearer))
                .andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getContentAsString()).contains("100000000000000000.00");
    }

        @Test
        void summaryUsesOneConsistentSnapshotDuringConcurrentPosting() throws Exception {
                long bank = account(bearer, "Bank", "MONEY", "BANK", "100");
                long expense = category(bearer, "Food", "EXPENSE");
                CountDownLatch balancesRead = new CountDownLatch(1);
                CountDownLatch postingFinished = new CountDownLatch(1);
                doAnswer(invocation -> {
                        Object result = invocation.callRealMethod();
                        balancesRead.countDown();
                        if (!postingFinished.await(20, TimeUnit.SECONDS)) throw new IllegalStateException("Posting did not complete");
                        return result;
                }).when(ledgerBalances).financialAccountBalances(anyLong());
                ExecutorService executor = Executors.newSingleThreadExecutor();
                try {
                        Future<MvcResult> summary = executor.submit(() ->
                                        mvc.perform(get(DASHBOARD + "/summary").header("Authorization", bearer)).andReturn());
                        assertThat(balancesRead.await(20, TimeUnit.SECONDS)).isTrue();
                        transaction(bearer, "concurrent-expense", request("EXPENSE", "10", "2026-03-01", bank, null, null, expense));
                        postingFinished.countDown();
                        MvcResult result = summary.get(20, TimeUnit.SECONDS);
                        assertThat(result.getResponse().getStatus()).isEqualTo(200);
                        JsonNode data = mapper.readTree(result.getResponse().getContentAsString()).path("data");
                        assertThat(data.path("totalAvailableMoney").decimalValue()).isEqualByComparingTo("100");
                        assertThat(data.path("currentPeriodExpenses").decimalValue()).isEqualByComparingTo("0");
                } finally {
                        postingFinished.countDown();
                        executor.shutdownNow();
                }
        }

    @Test
    void recentTransactionsAreLimitedAndSortedWithoutNPlusOneQueries() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "0");
        long category = category(bearer, "Salary", "INCOME");
        List<Long> ids = new ArrayList<>();
        for (int index = 0; index < 12; index++) {
            Map<String, Object> input = request("INCOME", "1", "2026-03-02", null, bank, null, category);
            input.put("description", "Entry " + index);
            long id = transaction(bearer, "recent-" + index, input);
            ids.add(id);
            jdbc.update("UPDATE financial_transactions SET created_at = ? WHERE id = ?",
                    Timestamp.from(Instant.parse("2026-03-01T00:00:00Z").plusSeconds(index)), id);
        }
        long earlier = transaction(bearer, "earlier", request("INCOME", "1", "2026-03-01", null, bank, null, category));
        jdbc.update("UPDATE financial_transactions SET created_at = ? WHERE id = ?", Timestamp.from(Instant.parse("2026-03-10T00:00:00Z")), earlier);
        long otherBank = account(otherBearer, "Foreign", "MONEY", "BANK", "0");
        long otherCategory = category(otherBearer, "Foreign", "INCOME");
        transaction(otherBearer, "foreign", request("INCOME", "100", "2027-01-01", null, otherBank, null, otherCategory));
        mvc.perform(patch("/api/v1/categories/" + category + "/deactivate").header("Authorization", bearer)).andExpect(status().isOk());
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        mvc.perform(get(DASHBOARD + "/recent-transactions").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(10))
                .andExpect(jsonPath("$.data[0].id").value(ids.get(11)))
                .andExpect(jsonPath("$.data[9].id").value(ids.get(2)))
                .andExpect(jsonPath("$.data[0].accountName").value("Bank"))
                .andExpect(jsonPath("$.data[0].categoryName").value("Salary"))
                .andExpect(jsonPath("$.data[0].description").value("Entry 11"));
        assertThat(statistics.getPrepareStatementCount()).isLessThanOrEqualTo(2);
        statistics.clear();
        mvc.perform(get(DASHBOARD + "/accounts").header("Authorization", bearer)).andExpect(status().isOk());
        assertThat(statistics.getPrepareStatementCount()).isLessThanOrEqualTo(2);
        statistics.clear();
        mvc.perform(get(DASHBOARD + "/summary").header("Authorization", bearer)).andExpect(status().isOk());
        assertThat(statistics.getPrepareStatementCount()).isLessThanOrEqualTo(3);
        statistics.clear();
        mvc.perform(get(DASHBOARD + "/outstanding").header("Authorization", bearer)).andExpect(status().isOk());
        // One constant aggregate for direct personal debts is added to the legacy loan queries.
        assertThat(statistics.getPrepareStatementCount()).isLessThanOrEqualTo(4);
    }

    @Test
    void validatesMonthAndYearAndSanitizesDatabaseFailures() throws Exception {
        for (String month : List.of("0", "13", "bad")) {
            mvc.perform(get(DASHBOARD + "/monthly-summary").header("Authorization", bearer).param("month", month))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_MONTH"));
        }
        for (String year : List.of("0", "10000", "bad")) {
            mvc.perform(get(DASHBOARD + "/monthly-summary").header("Authorization", bearer).param("year", year))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_YEAR"));
        }
        mvc.perform(get(DASHBOARD + "/monthly-summary").header("Authorization", bearer).param("year", "9999").param("month", "12"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.income").value(0));
        mvc.perform(get(DASHBOARD + "/monthly-summary").header("Authorization", bearer).param("year", "1").param("month", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.income").value(0));
        doThrow(new DataAccessResourceFailureException("Sensitive database detail"))
                .when(entries).totalsForFinancialAccounts(anyLong());
        MvcResult result = mvc.perform(get(DASHBOARD + "/summary").header("Authorization", bearer))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.errorCode").value("DASHBOARD_DATA_UNAVAILABLE")).andReturn();
        assertThat(result.getResponse().getContentAsString()).doesNotContain("Sensitive", "Exception", "SELECT");
    }

    private void compareBalanceWithAccountApi(JsonNode account) throws Exception {
        long id = account.path("id").asLong();
        MvcResult result = mvc.perform(get("/api/v1/accounts/" + id + "/balance").header("Authorization", bearer))
                .andExpect(status().isOk()).andReturn();
        BigDecimal dashboardBalance = new BigDecimal(account.path("balance").asText());
        BigDecimal accountBalance = new BigDecimal(mapper.readTree(result.getResponse().getContentAsString()).path("data").path("balance").asText());
        assertThat(dashboardBalance).isEqualByComparingTo(accountBalance);
    }

    private long account(String authorization, String name, String group, String type, String amount) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("accountGroup", group);
        if (type != null) body.put("accountType", type);
        body.put("openingBalance", new BigDecimal(amount));
        return id(mvc.perform(post("/api/v1/accounts").header("Authorization", authorization)
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)))
                .andExpect(status().isCreated()).andReturn());
    }

    private long category(String authorization, String name, String type) throws Exception {
        return id(mvc.perform(post("/api/v1/categories").header("Authorization", authorization)
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of("name", name, "type", type))))
                .andExpect(status().isCreated()).andReturn());
    }

    private Map<String, Object> request(String type, String amount, String date, Long source, Long destination, Long person, Long category) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", type);
        body.put("amount", new BigDecimal(amount));
        body.put("transactionDate", date);
        if (source != null) body.put("sourceAccountId", source);
        if (destination != null) body.put("destinationAccountId", destination);
        if (person != null) body.put("personAccountId", person);
        if (category != null) body.put("categoryId", category);
        return body;
    }

    private long transaction(String authorization, String key, Map<String, Object> body) throws Exception {
        return id(mvc.perform(post("/api/v1/transactions").header("Authorization", authorization)
                        .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(body))).andExpect(status().isCreated()).andReturn());
    }

    private void repay(String key, long original, String amount, long account) throws Exception {
        mvc.perform(post("/api/v1/repayments").header("Authorization", bearer).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of(
                                "originalTransactionId", original, "amount", new BigDecimal(amount),
                                "accountId", account, "transactionDate", "2026-03-01"))))
                .andExpect(status().isCreated());
    }

    private long id(MvcResult result) throws Exception {
        return mapper.readTree(result.getResponse().getContentAsString()).path("data").path("id").asLong();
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

    @TestConfiguration
    static class FixedClockConfig {
        @Bean @Primary
        Clock fixedDashboardClock() {
            return Clock.fixed(Instant.parse("2026-03-01T00:15:00Z"), ZoneOffset.UTC);
        }
    }
}