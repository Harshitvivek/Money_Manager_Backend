package com.moneymanager.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moneymanager.security.JwtService;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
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
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReportTests {
    private static final String REPORTS = "/api/v1/reports";
    private static final String TRANSACTIONS = "/api/v1/transactions";
    private static final String ACCOUNTS = "/api/v1/accounts";
    private static final String CATEGORIES = "/api/v1/categories";
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwords;
    @Autowired private JwtService jwt;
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
    void monthlyReportReturnsTotalsAndPostedTransactionCount() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "1000");
        long income = category(bearer, "Salary", "INCOME");
        long expense = category(bearer, "Food", "EXPENSE");
        transaction("income-1", request("INCOME", "400", "2026-01-10", null, bank, null, income)).andExpect(status().isCreated());
        transaction("income-2", request("INCOME", "100", "2026-01-20", null, bank, null, income)).andExpect(status().isCreated());
        transaction("expense-1", request("EXPENSE", "150", "2026-01-15", bank, null, null, expense)).andExpect(status().isCreated());
        transaction("feb", request("INCOME", "999", "2026-02-01", null, bank, null, income)).andExpect(status().isCreated());
        mvc.perform(get(REPORTS + "/monthly-summary").header("Authorization", bearer)
                        .param("year", "2026").param("month", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.year").value(2026))
                .andExpect(jsonPath("$.data.month").value(1)).andExpect(jsonPath("$.data.totalIncome").value(500))
                .andExpect(jsonPath("$.data.totalExpenses").value(150)).andExpect(jsonPath("$.data.netIncome").value(350))
                .andExpect(jsonPath("$.data.transactionCount").value(3));
        mvc.perform(get(REPORTS + "/monthly-summary").header("Authorization", bearer)
                        .param("year", "2026").param("month", "13"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_MONTH"));
        mvc.perform(get(REPORTS + "/monthly-summary").header("Authorization", bearer)
                        .param("year", "0").param("month", "1"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_YEAR"));
    }

    @Test
    void categoryReportUsesAggregatesPercentagesAndDateFilters() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "1000");
        long salary = category(bearer, "Salary", "INCOME");
        long bonus = category(bearer, "Bonus", "INCOME");
        long food = category(bearer, "Food", "EXPENSE");
        long transport = category(bearer, "Transport", "EXPENSE");
        transaction("salary", request("INCOME", "400", "2026-01-10", null, bank, null, salary)).andExpect(status().isCreated());
        transaction("bonus", request("INCOME", "100", "2026-01-20", null, bank, null, bonus)).andExpect(status().isCreated());
        transaction("food", request("EXPENSE", "60", "2026-01-12", bank, null, null, food)).andExpect(status().isCreated());
        transaction("transport", request("EXPENSE", "40", "2026-01-18", bank, null, null, transport)).andExpect(status().isCreated());
        transaction("outside", request("INCOME", "999", "2026-02-01", null, bank, null, bonus)).andExpect(status().isCreated());
        mvc.perform(get(REPORTS + "/category-summary").header("Authorization", bearer)
                        .param("type", "INCOME").param("fromDate", "2026-01-01").param("toDate", "2026-01-31"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalAmount").value(500))
                .andExpect(jsonPath("$.data.categories.length()").value(2))
                .andExpect(jsonPath("$.data.categories[0].categoryName").value("Salary"))
                .andExpect(jsonPath("$.data.categories[0].totalAmount").value(400))
                .andExpect(jsonPath("$.data.categories[0].percentage").value(80.00));
        mvc.perform(get(REPORTS + "/category-summary").header("Authorization", bearer)
                        .param("type", "EXPENSE").param("fromDate", "2026-01-01").param("toDate", "2026-01-31"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalAmount").value(100))
                .andExpect(jsonPath("$.data.categories[0].categoryName").value("Food"))
                .andExpect(jsonPath("$.data.categories[1].categoryName").value("Transport"));
        mvc.perform(get(REPORTS + "/category-summary").header("Authorization", bearer)
                        .param("type", "TRANSFER").param("fromDate", "2026-01-01").param("toDate", "2026-01-31"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_REPORT_TYPE"));
        mvc.perform(get(REPORTS + "/category-summary").header("Authorization", bearer)
                        .param("type", "EXPENSE").param("fromDate", "2026-02-01").param("toDate", "2026-01-01"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_DATE_RANGE"));
    }

    @Test
    void accountStatementUsesHistoricalOpeningRunningAndClosingBalances() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "1000");
        long salary = category(bearer, "Salary", "INCOME");
        long food = category(bearer, "Food", "EXPENSE");
        transaction("income-dec", request("INCOME", "100", "2025-12-10", null, bank, null, salary)).andExpect(status().isCreated());
        transaction("income-january", request("INCOME", "500", "2026-01-10", null, bank, null, salary)).andExpect(status().isCreated());
        transaction("expense-january", request("EXPENSE", "200", "2026-01-20", bank, null, null, food)).andExpect(status().isCreated());
        transaction("income-february", request("INCOME", "300", "2026-02-10", null, bank, null, salary)).andExpect(status().isCreated());
        mvc.perform(get(REPORTS + "/account-statement").header("Authorization", bearer)
                        .param("accountId", Long.toString(bank)).param("fromDate", "2026-01-01")
                        .param("toDate", "2026-01-31").param("page", "0").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.openingBalance").value(1100))
                .andExpect(jsonPath("$.data.closingBalance").value(1400))
                .andExpect(jsonPath("$.data.transactions.totalElements").value(2))
                .andExpect(jsonPath("$.data.transactions.totalPages").value(2))
                .andExpect(jsonPath("$.data.transactions.items[0].signedMovement").value(500))
                .andExpect(jsonPath("$.data.transactions.items[0].credit").value(500))
                .andExpect(jsonPath("$.data.transactions.items[0].runningBalance").value(1600));
        mvc.perform(get(REPORTS + "/account-statement").header("Authorization", bearer)
                        .param("accountId", Long.toString(bank)).param("fromDate", "2026-01-01")
                        .param("toDate", "2026-01-31").param("page", "1").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.transactions.items[0].signedMovement").value(-200))
                .andExpect(jsonPath("$.data.transactions.items[0].debit").value(200))
                .andExpect(jsonPath("$.data.transactions.items[0].runningBalance").value(1400));
        mvc.perform(get(REPORTS + "/account-statement").header("Authorization", bearer)
                        .param("accountId", Long.toString(bank)).param("fromDate", "2026-02-01")
                        .param("toDate", "2026-02-28").param("page", "0").param("size", "20"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.openingBalance").value(1400))
                .andExpect(jsonPath("$.data.closingBalance").value(1700))
                .andExpect(jsonPath("$.data.transactions.items[0].runningBalance").value(1700));
    }

    @Test
    void correctionMovesExpenseBetweenMonthsAndPreservesPagedRunningBalances() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "1000");
        long food = category(bearer, "Food", "EXPENSE");
        long expense = id(transaction("nov-expense", request("EXPENSE", "100", "2026-11-10",
                bank, null, null, food)).andExpect(status().isCreated()).andReturn());
        Map<String, Object> replacement = request("EXPENSE", "150", "2026-12-10", bank, null, null, food);
        mvc.perform(put(TRANSACTIONS + "/" + expense).header("Authorization", bearer)
                        .header("Idempotency-Key", "move-expense").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(replacement)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(1));
        assertThat(mapper.readTree(jdbc.queryForObject("SELECT snapshot FROM transaction_revisions WHERE transaction_id = ?",
                String.class, expense)).path("transactionDate").asText()).isEqualTo("2026-11-10");
        statement(bank, "2026-11-01", "2026-11-30", 0, 1)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.openingBalance").value(1000))
                .andExpect(jsonPath("$.data.closingBalance").value(1000))
                .andExpect(jsonPath("$.data.transactions.totalElements").value(2))
                .andExpect(jsonPath("$.data.transactions.items[0].transactionDate").value("2026-11-10"))
                .andExpect(jsonPath("$.data.transactions.items[0].entryKind").value("POST"))
                .andExpect(jsonPath("$.data.transactions.items[0].revision").value(0))
                .andExpect(jsonPath("$.data.transactions.items[0].runningBalance").value(900));
        statement(bank, "2026-11-01", "2026-11-30", 1, 1)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.transactions.items[0].entryKind").value("CORRECTION_REVERSAL"))
                .andExpect(jsonPath("$.data.transactions.items[0].revision").value(1))
                .andExpect(jsonPath("$.data.transactions.items[0].runningBalance").value(1000));
        statement(bank, "2026-12-01", "2026-12-31", 0, 1)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.openingBalance").value(1000))
                .andExpect(jsonPath("$.data.closingBalance").value(850))
                .andExpect(jsonPath("$.data.transactions.items[0].transactionDate").value("2026-12-10"))
                .andExpect(jsonPath("$.data.transactions.items[0].entryKind").value("CORRECTION_POST"))
                .andExpect(jsonPath("$.data.transactions.items[0].runningBalance").value(850));
        mvc.perform(post(TRANSACTIONS + "/" + expense + "/reverse").header("Authorization", bearer)
                        .header("Idempotency-Key", "reverse-expense")).andExpect(status().isOk());
        statement(bank, "2026-12-01", "2026-12-31", 1, 1)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.closingBalance").value(1000))
                .andExpect(jsonPath("$.data.transactions.items[0].entryKind").value("REVERSAL"))
                .andExpect(jsonPath("$.data.transactions.items[0].revision").value(2))
                .andExpect(jsonPath("$.data.transactions.items[0].runningBalance").value(1000));
    }

    @Test
    void personRepaymentMovementDoesNotChangeTheRemainingPayableIntoAReceivable() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "1000");
        long person = account(bearer, "Person", "PERSON", null, "0");
        long borrow = id(transaction("borrow-1000", request("BORROW", "1000", "2026-01-10",
                null, bank, person, null)).andExpect(status().isCreated()).andReturn());
        repay("repay-300", borrow, "300", bank);
        statement(person, "2026-01-01", "2026-01-31", 1, 1)
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.closingBalance").value(-700))
                .andExpect(jsonPath("$.data.transactions.items[0].signedMovement").value(300))
                .andExpect(jsonPath("$.data.transactions.items[0].personMovement").value("RECEIVABLE"))
                .andExpect(jsonPath("$.data.transactions.items[0].runningBalance").value(-700))
                .andExpect(jsonPath("$.data.transactions.items[0].entryKind").value("POST"))
                .andExpect(jsonPath("$.data.transactions.items[0].revision").value(0));
    }

    @Test
    void personAccountStatementIdentifiesReceivableAndPayableMovements() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "1000");
        long rahul = account(bearer, "Rahul", "PERSON", null, "0");
        long amit = account(bearer, "Amit", "PERSON", null, "0");
        long lend = id(transactionWithBearer(bearer, "lend", request("LEND", "100", "2026-01-10", bank, null, rahul, null)).andExpect(status().isCreated()).andReturn());
        transactionWithBearer(bearer, "borrow", request("BORROW", "50", "2026-01-15", null, bank, amit, null)).andExpect(status().isCreated());
        repay("receive", lend, "30", bank);
        mvc.perform(get(REPORTS + "/account-statement").header("Authorization", bearer)
                        .param("accountId", Long.toString(rahul)).param("fromDate", "2026-01-01")
                        .param("toDate", "2026-01-31").param("page", "0").param("size", "20"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.openingBalance").value(0))
                .andExpect(jsonPath("$.data.closingBalance").value(70))
                .andExpect(jsonPath("$.data.transactions.items[0].personMovement").value("RECEIVABLE"))
                .andExpect(jsonPath("$.data.transactions.items[1].personMovement").value("PAYABLE"));
        mvc.perform(get(REPORTS + "/account-statement").header("Authorization", bearer)
                        .param("accountId", Long.toString(amit)).param("fromDate", "2026-01-01")
                        .param("toDate", "2026-01-31").param("page", "0").param("size", "20"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.openingBalance").value(0))
                .andExpect(jsonPath("$.data.closingBalance").value(-50))
                .andExpect(jsonPath("$.data.transactions.items[0].personMovement").value("PAYABLE"));
    }

    @Test
    void lendingBorrowingReportUsesRepaymentTotalsAndOutstandingFilters() throws Exception {
        long bank = account(bearer, "Bank", "MONEY", "BANK", "50000");
        long rahul = account(bearer, "Rahul", "PERSON", null, "0");
        long amit = account(bearer, "Amit", "PERSON", null, "0");
        long lend = id(transactionWithBearer(bearer, "lend", request("LEND", "10000", "2026-01-01", bank, null, rahul, null)).andExpect(status().isCreated()).andReturn());
        long borrow = id(transactionWithBearer(bearer, "borrow", request("BORROW", "20000", "2026-01-01", null, bank, amit, null)).andExpect(status().isCreated()).andReturn());
        repay("receive", lend, "3000", bank);
        repay("paid", borrow, "5000", bank);
        mvc.perform(get(REPORTS + "/lending-borrowing").header("Authorization", bearer)
                        .param("personId", Long.toString(rahul)).param("type", "LEND").param("status", "PARTIALLY_REPAID"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalLent").value(10000))
                .andExpect(jsonPath("$.data.totalBorrowed").value(20000))
                .andExpect(jsonPath("$.data.totalReceivedThroughRepayments").value(3000))
                .andExpect(jsonPath("$.data.totalRepaid").value(5000))
                .andExpect(jsonPath("$.data.currentReceivable").value(7000))
                .andExpect(jsonPath("$.data.currentPayable").value(15000))
                .andExpect(jsonPath("$.data.outstanding.items[0].remainingAmount").value(7000));
    }

    @Test
    void reportsRequireAuthenticationValidateFiltersAndIsolateUsers() throws Exception {
        long foreign = account(otherBearer, "Foreign", "MONEY", "BANK", "500");
        mvc.perform(get(REPORTS + "/monthly-summary").param("year", "2026").param("month", "1"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(REPORTS + "/account-statement").header("Authorization", bearer)
                        .param("accountId", Long.toString(foreign)).param("fromDate", "2026-01-01")
                        .param("toDate", "2026-01-31").param("page", "0").param("size", "20"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("ACCOUNT_NOT_FOUND"));
        mvc.perform(get(REPORTS + "/category-summary").header("Authorization", bearer)
                        .param("type", "EXPENSE").param("fromDate", "2026-02-01").param("toDate", "2026-01-01"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_DATE_RANGE"));
        mvc.perform(get(REPORTS + "/account-statement").header("Authorization", bearer)
                        .param("accountId", "999").param("fromDate", "2026-01-01")
                        .param("toDate", "2026-01-31").param("size", "101"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(REPORTS + "/lending-borrowing").header("Authorization", bearer)
                        .param("type", "TRANSFER"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_REPAYMENT_TRANSACTION"));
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
        return id(mvc.perform(post(CATEGORIES).header("Authorization", authorization)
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

    private org.springframework.test.web.servlet.ResultActions transaction(String key, Map<String, Object> body) throws Exception {
        return transactionWithBearer(bearer, key, body);
    }

    private long transactionId(String authorization, String key, Map<String, Object> body) throws Exception {
        return id(transactionWithBearer(authorization, key, body).andExpect(status().isCreated()).andReturn());
    }

    private org.springframework.test.web.servlet.ResultActions transactionWithBearer(String authorization, String key, Map<String, Object> body) throws Exception {
        return mvc.perform(post(TRANSACTIONS).header("Authorization", authorization).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)));
    }

    private void repay(String key, long original, String amount, long account) throws Exception {
        mvc.perform(post("/api/v1/repayments").header("Authorization", bearer).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of(
                                "originalTransactionId", original, "amount", new BigDecimal(amount),
                                "accountId", account, "transactionDate", "2026-01-20"))))
                .andExpect(status().isCreated());
    }

    private org.springframework.test.web.servlet.ResultActions statement(long account, String from, String to,
                                                                          int page, int size) throws Exception {
        return mvc.perform(get(REPORTS + "/account-statement").header("Authorization", bearer)
                .param("accountId", Long.toString(account)).param("fromDate", from).param("toDate", to)
                .param("page", Integer.toString(page)).param("size", Integer.toString(size)));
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
}
