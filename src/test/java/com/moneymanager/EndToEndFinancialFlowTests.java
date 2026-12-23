package com.moneymanager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {"app.otp.enabled=false", "app.otp.hash-secret=", "app.sms.provider=http"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class EndToEndFinancialFlowTests {
    private static final String MOBILE = "+919876543210";
    private static final String PASSWORD = "StrongPassword123";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM repayments");
        jdbc.update("DELETE FROM transaction_dependencies");
        jdbc.update("DELETE FROM financial_transaction_categories");
        jdbc.update("DELETE FROM transaction_revisions");
        jdbc.update("DELETE FROM account_entries");
        jdbc.update("DELETE FROM financial_write_requests");
        jdbc.update("DELETE FROM financial_transactions");
        jdbc.update("DELETE FROM accounts");
        jdbc.update("DELETE FROM categories");
        jdbc.update("DELETE FROM refresh_tokens");
        jdbc.update("DELETE FROM pending_registrations");
        jdbc.update("DELETE FROM otp_verifications");
        jdbc.update("DELETE FROM users");
    }

    @ParameterizedTest
    @ValueSource(strings = {"12345", "abcde", "ABCDE", "!!!!!"})
    void directRegistrationAndLoginAcceptFiveCharactersWithoutComplexityRules(String password) throws Exception {
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("mobileNumber", MOBILE, "password", password,
                                "confirmPassword", password))))
                .andExpect(status().isCreated());
        MvcResult csrfResult = mvc.perform(get("/api/v1/auth/csrf")).andExpect(status().isOk()).andReturn();
        String csrf = mapper.readTree(csrfResult.getResponse().getContentAsString()).path("data").path("token").asText();
        mvc.perform(post("/api/v1/auth/login").cookie(csrfResult.getResponse().getCookie("__Host-XSRF-TOKEN"))
                        .header("X-CSRF-TOKEN", csrf).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("mobileNumber", MOBILE, "password", password))))
                .andExpect(status().isOk());
    }

    @Test
    void directRegistrationEnforcesMinimumLengthAndPasswordEncoderByteLimit() throws Exception {
        for (String password : java.util.List.of("1234", "a".repeat(73), "\u00e9".repeat(37))) {
            mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsString(Map.of("mobileNumber", MOBILE, "password", password,
                                    "confirmPassword", password))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("PASSWORD_WEAK"));
        }
        String password = "a".repeat(72);
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("mobileNumber", MOBILE, "password", password,
                                "confirmPassword", password))))
                .andExpect(status().isCreated());
    }

    @Test
    void completeFinancialWorkflow() throws Exception {
        String registration = mapper.writeValueAsString(Map.of("mobileNumber", MOBILE, "password", PASSWORD,
                "confirmPassword", PASSWORD));
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content(registration))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content(registration))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/v1/auth/register/send-otp").contentType(MediaType.APPLICATION_JSON).content(registration))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/auth/forgot-password/reset").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("mobileNumber", MOBILE, "otp", "123456",
                                "newPassword", "AnotherPassword123", "confirmPassword", "AnotherPassword123"))))
                .andExpect(status().isNotFound());

        MvcResult csrfResult = mvc.perform(get("/api/v1/auth/csrf")).andExpect(status().isOk()).andReturn();
        String csrf = mapper.readTree(csrfResult.getResponse().getContentAsString()).path("data").path("token").asText();
        Cookie csrfCookie = csrfResult.getResponse().getCookie("__Host-XSRF-TOKEN");

        MvcResult login = mvc.perform(post("/api/v1/auth/login").cookie(csrfCookie).header("X-CSRF-TOKEN", csrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("mobileNumber", MOBILE, "password", PASSWORD))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.user.mobileVerified").value(false)).andReturn();
        MvcResult rotation = mvc.perform(post("/api/v1/auth/refresh").cookie(csrfCookie,
                        login.getResponse().getCookie("__Host-refresh")).header("X-CSRF-TOKEN", csrf))
                .andExpect(status().isOk()).andReturn();
        String access = mapper.readTree(rotation.getResponse().getContentAsString()).path("data").path("accessToken").asText();
        String auth = "Bearer " + access;
        Cookie refresh = rotation.getResponse().getCookie("__Host-refresh");

        long bank = createAccount(auth, "Bank", "MONEY", "BANK", "50000");
        long wallet = createAccount(auth, "Wallet", "MONEY", "WALLET", "0");
        long rahul = createAccount(auth, "Rahul", "PERSON", null, "0");
        long amit = createAccount(auth, "Amit", "PERSON", null, "0");
        long expenseCategory = jdbc.queryForObject("SELECT id FROM categories WHERE name = 'Food' AND type = 'EXPENSE'", Long.class);
        long incomeCategory = jdbc.queryForObject("SELECT id FROM categories WHERE name = 'Salary' AND type = 'INCOME'", Long.class);

        long expense = transaction(auth, "expense", "EXPENSE", "5000", bank, null, null, expenseCategory);
        long lend = transaction(auth, "lend", "LEND", "10000", bank, null, rahul, null);
        long borrow = transaction(auth, "borrow", "BORROW", "20000", null, bank, amit, null);
        long income = transaction(auth, "income", "INCOME", "1000", null, bank, null, incomeCategory);
        long transfer = transaction(auth, "transfer", "TRANSFER", "2500", bank, wallet, null, null);

        assertThat(expense).isPositive();
        assertThat(lend).isPositive();
        assertThat(borrow).isPositive();
        assertThat(income).isPositive();
        assertThat(transfer).isPositive();

        mvc.perform(post("/api/v1/repayments").header("Authorization", auth).header("Idempotency-Key", "receive")
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of(
                                "originalTransactionId", lend, "amount", new BigDecimal("3000"), "accountId", bank,
                                "transactionDate", "2026-11-28", "description", "Partial"))))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/v1/repayments").header("Authorization", auth).header("Idempotency-Key", "receive-remaining")
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of(
                                "originalTransactionId", lend, "amount", new BigDecimal("7000"), "accountId", bank,
                                "transactionDate", "2026-11-28", "description", "Full"))))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/v1/repayments").header("Authorization", auth).header("Idempotency-Key", "pay")
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of(
                                "originalTransactionId", borrow, "amount", new BigDecimal("5000"), "accountId", bank,
                                "transactionDate", "2026-11-28", "description", "Partial"))))
                .andExpect(status().isCreated());

        mvc.perform(get("/api/v1/dashboard/summary").header("Authorization", auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalAvailableMoney").exists());
        mvc.perform(get("/api/v1/reports/monthly-summary").header("Authorization", auth)
                        .param("year", "2026").param("month", "11")).andExpect(status().isOk());
        mvc.perform(get("/api/v1/reports/account-statement").header("Authorization", auth)
                        .param("accountId", Long.toString(bank)).param("fromDate", "2026-01-01")
                        .param("toDate", "2026-12-31").param("page", "0").param("size", "20")).andExpect(status().isOk());

        assertBalance(auth, bank, "58500");
        assertBalance(auth, rahul, "0");
        assertBalance(auth, amit, "-15000");

        mvc.perform(post("/api/v1/auth/logout").cookie(csrfCookie, refresh).header("X-CSRF-TOKEN", csrf)
                        .header("Authorization", auth)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/accounts").header("Authorization", auth)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/accounts")).andExpect(status().isUnauthorized());

        mvc.perform(get("/api/v1/users/me").header("Authorization", auth)).andExpect(status().isOk());
    }

    private long createAccount(String auth, String name, String group, String type, String amount) throws Exception {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("name", name); body.put("accountGroup", group);
        if (type != null) body.put("accountType", type);
        body.put("openingBalance", new BigDecimal(amount));
        return id(mvc.perform(post("/api/v1/accounts").header("Authorization", auth)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)))
                .andExpect(status().isCreated()).andReturn());
    }

    private long createCategory(String auth, String name, String type) throws Exception {
        return id(mvc.perform(post("/api/v1/categories").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of("name", name, "type", type))))
                .andExpect(status().isCreated()).andReturn());
    }

    private long transaction(String auth, String key, String type, String amount, Long source, Long destination,
                             Long person, Long category) throws Exception {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("type", type); body.put("amount", new BigDecimal(amount)); body.put("transactionDate", "2026-11-28");
        if (source != null) body.put("sourceAccountId", source);
        if (destination != null) body.put("destinationAccountId", destination);
        if (person != null) body.put("personAccountId", person);
        if (category != null) body.put("categoryId", category);
        return id(mvc.perform(post("/api/v1/transactions").header("Authorization", auth).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)))
                .andExpect(status().isCreated()).andReturn());
    }

    private void assertBalance(String auth, long accountId, String expected) throws Exception {
        MvcResult result = mvc.perform(get("/api/v1/accounts/" + accountId + "/balance").header("Authorization", auth))
                .andExpect(status().isOk()).andReturn();
        BigDecimal actual = new BigDecimal(mapper.readTree(result.getResponse().getContentAsString()).path("data").path("balance").asText());
        assertThat(actual).isEqualByComparingTo(expected);
    }

    private long id(MvcResult result) throws Exception {
        return mapper.readTree(result.getResponse().getContentAsString()).path("data").path("id").asLong();
    }

}
