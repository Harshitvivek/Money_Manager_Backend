package com.moneymanager.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moneymanager.account.service.AccountService;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.security.JwtService;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AccountTests {
    private static final String PATH = "/api/v1/accounts";
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwords;
    @Autowired private JwtService jwt;
    @Autowired private AccountService service;
    @Autowired private TransactionTemplate transactions;
    private User firstUser;
    private User secondUser;
    private String bearer;
    private String otherBearer;

    @BeforeEach
    void setUp() {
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
    void clearAccounts() {
        jdbc.update("DELETE FROM accounts");
    }

    @Test
    void supportsAllGroupsAndOpeningBalances() throws Exception {
        long money = createId(bearer, "Cash", "MONEY", "CASH", "120.50");
        long personPositive = createId(bearer, "Person A", "PERSON", null, "100.00");
        long personNegative = createId(bearer, "Person B", "PERSON", null, "-42.25");
        long personZero = createId(bearer, "Person C", "PERSON", null, "0");
        long custom = createId(bearer, "Collection", "CUSTOM", null, "0");
        for (String type : new String[]{"BANK", "WALLET", "OTHER"}) {
            create(bearer, type, "MONEY", type, "0").andExpect(status().isCreated());
        }
        mvc.perform(get(PATH + "/" + money).header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.name").value("Cash"))
                .andExpect(jsonPath("$.data.accountGroup").value("MONEY"))
                .andExpect(jsonPath("$.data.accountType").value("CASH"))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.createdAt").isNotEmpty());
        balance(money).andExpect(jsonPath("$.data.balance").value(120.5));
        balance(personPositive).andExpect(jsonPath("$.data.balance").value(100));
        balance(personNegative).andExpect(jsonPath("$.data.balance").value(-42.25));
        balance(personZero).andExpect(jsonPath("$.data.balance").value(0));
        balance(custom).andExpect(jsonPath("$.data.balance").value(0));
        mvc.perform(get(PATH + "/" + money + "/statement").header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.openingBalance").value(120.5))
                .andExpect(jsonPath("$.data.balance").value(120.5))
                .andExpect(jsonPath("$.data.transactions").isEmpty());
    }

        @Test
        void retainsExactDecimalPrecisionAtDatabaseLimit() throws Exception {
                BigDecimal amount = new BigDecimal("99999999999999999.99");
                long id = createId(bearer, "Large", "MONEY", "BANK", amount.toPlainString());
                BigDecimal stored = jdbc.queryForObject("SELECT opening_balance FROM accounts WHERE id = ?", BigDecimal.class, id);
                assertThat(stored).isEqualByComparingTo(amount);
                MvcResult result = mvc.perform(get(PATH + "/" + id + "/balance").header("Authorization", bearer))
                                .andExpect(status().isOk()).andReturn();
                assertThat(result.getResponse().getContentAsString()).contains("99999999999999999.99");
        }

    @Test
    void rejectsInvalidGroupsTypesAndBalances() throws Exception {
        create(bearer, "Bad", "UNKNOWN", null, "0").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_ACCOUNT_GROUP"))
                .andExpect(jsonPath("$.errors.accountGroup").isNotEmpty());
        create(bearer, "Bad", "MONEY", null, "0").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_ACCOUNT_TYPE"))
                .andExpect(jsonPath("$.errors.accountType").isNotEmpty());
        create(bearer, "Bad", "PERSON", "CASH", "0").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_ACCOUNT_TYPE"));
        create(bearer, "Bad", "CUSTOM", "OTHER", "0").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_ACCOUNT_TYPE"));
        create(bearer, "Bad", "MONEY", "BANK", "-0.01").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_OPENING_BALANCE"))
                .andExpect(jsonPath("$.errors.openingBalance").isNotEmpty());
        create(bearer, "Bad", "CUSTOM", null, "1").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_OPENING_BALANCE"));
        create(bearer, "Bad", "CUSTOM", null, "-1").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_OPENING_BALANCE"));
        create(bearer, "Bad", "PERSON", null, "1.001").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_OPENING_BALANCE"));
        create(bearer, "Bad", "MONEY", "BANK", "100000000000000000").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_OPENING_BALANCE"));
        mvc.perform(post(PATH).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Bad\",\"accountGroup\":\"MONEY\",\"accountType\":\"CASH\",\"openingBalance\":\"2\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_OPENING_BALANCE"));
    }

    @Test
    void validatesNamesDescriptionsAndRejectsClientUserIds() throws Exception {
        create(bearer, " ", "CUSTOM", null, "0").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.name").isNotEmpty());
        create(bearer, "a".repeat(101), "CUSTOM", null, "0").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.name").isNotEmpty());
        Map<String, Object> input = request("Valid", "MONEY", "CASH", "0");
        input.put("description", "x".repeat(501));
        input.put("userId", secondUser.getId());
        mvc.perform(post(PATH).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(input)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.description").isNotEmpty())
                .andExpect(jsonPath("$.errors.userId").value("Field is not editable"));
        input.remove("description");
        mvc.perform(post(PATH).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(input)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.userId").isNotEmpty());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM accounts", Integer.class)).isZero();
    }

    @Test
    void namesAreUniquePerUserAndGroupEvenWhenArchived() throws Exception {
        long id = createId(bearer, " Cash ", "MONEY", "CASH", "0");
        create(bearer, "cash", "MONEY", "BANK", "0").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("ACCOUNT_NAME_ALREADY_EXISTS"));
        create(bearer, "cash", "PERSON", null, "0").andExpect(status().isCreated());
        create(otherBearer, "cash", "MONEY", "CASH", "0").andExpect(status().isCreated());
        mvc.perform(patch(PATH + "/" + id + "/archive").header("Authorization", bearer)).andExpect(status().isOk());
        create(bearer, "CASH", "MONEY", "CASH", "0").andExpect(status().isConflict());
        long another = createId(bearer, "Travel", "MONEY", "WALLET", "0");
        mvc.perform(put(PATH + "/" + another).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"cash\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("ACCOUNT_NAME_ALREADY_EXISTS"));
    }

    @Test
    void updateArchiveRestoreAndActiveAccountGuardWork() throws Exception {
        long id = createId(bearer, "Cash", "MONEY", "CASH", "10");
        mvc.perform(put(PATH + "/" + id).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"New name\",\"description\":\"Updated\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.name").value("New name"));
        mvc.perform(put(PATH + "/" + id).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"New name\",\"openingBalance\":999,\"status\":\"ACTIVE\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.openingBalance").isNotEmpty());
        balance(id).andExpect(jsonPath("$.data.balance").value(10));
        mvc.perform(patch(PATH + "/" + id + "/restore").header("Authorization", bearer))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("ACCOUNT_ALREADY_ACTIVE"));
        mvc.perform(patch(PATH + "/" + id + "/archive").header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ARCHIVED"));
        mvc.perform(patch(PATH + "/" + id + "/archive").header("Authorization", bearer))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("ACCOUNT_ALREADY_ARCHIVED"));
        assertThatThrownBy(() -> transactions.execute(status -> service.lockActiveFinancialAccount(firstUser.getId(), id)))
                .isInstanceOfSatisfying(ApiException.class,
                        exception -> assertThat(exception.getCode()).isEqualTo(ErrorCode.ACCOUNT_ARCHIVED));
        mvc.perform(get(PATH + "/" + id + "/balance").header("Authorization", bearer)).andExpect(status().isOk());
        mvc.perform(patch(PATH + "/" + id + "/restore").header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ACTIVE"));
        mvc.perform(delete(PATH + "/" + id).header("Authorization", bearer)).andExpect(status().isMethodNotAllowed());
        Long activeId = transactions.execute(status -> service.lockActiveFinancialAccount(firstUser.getId(), id).getId());
        assertThat(activeId).isEqualTo(id);
        long custom = createId(bearer, "Custom", "CUSTOM", null, "0");
        assertThatThrownBy(() -> transactions.execute(status -> service.lockActiveFinancialAccount(firstUser.getId(), custom)))
                .isInstanceOfSatisfying(ApiException.class,
                        exception -> assertThat(exception.getCode()).isEqualTo(ErrorCode.INVALID_ACCOUNT_GROUP));
    }

    @Test
    void databaseEnforcesFinancialAccountInvariants() throws Exception {
        long money = createId(bearer, "Money", "MONEY", "CASH", "0");
        long custom = createId(bearer, "Custom", "CUSTOM", null, "0");
        assertThatThrownBy(() -> jdbc.update("UPDATE accounts SET opening_balance = -1 WHERE id = ?", money))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE accounts SET opening_balance = 1 WHERE id = ?", custom))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE accounts SET account_type = 'BANK' WHERE id = ?", custom))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void listsFiltersAndPaginatesWithSafeSorting() throws Exception {
        createId(bearer, "Alpha", "MONEY", "CASH", "0");
        createId(bearer, "Beta", "MONEY", "BANK", "0");
        long archived = createId(bearer, "Gamma", "MONEY", "CASH", "0");
        createId(bearer, "100% Growth", "CUSTOM", null, "0");
        createId(bearer, "100X Growth", "CUSTOM", null, "0");
        createId(otherBearer, "Another", "MONEY", "CASH", "0");
        mvc.perform(patch(PATH + "/" + archived + "/archive").header("Authorization", bearer)).andExpect(status().isOk());
        mvc.perform(get(PATH).header("Authorization", bearer).param("accountGroup", "MONEY")
                        .param("status", "ACTIVE").param("sortBy", "name").param("sortDirection", "asc")
                        .param("page", "1").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.totalPages").value(2)).andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.items[0].name").value("Beta"));
        mvc.perform(get(PATH).header("Authorization", bearer).param("accountType", "CASH").param("search", "amm"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.items[0].name").value("Gamma"));
        mvc.perform(get(PATH).header("Authorization", bearer).param("search", "%"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.items[0].name").value("100% Growth"));
        mvc.perform(get(PATH).header("Authorization", bearer).param("sortBy", "user.passwordHash"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(PATH).header("Authorization", bearer).param("size", "101"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(PATH).header("Authorization", bearer).param("accountGroup", "PERSON").param("accountType", "CASH"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_ACCOUNT_TYPE"));
    }

    @Test
    void accountsArePrivateAcrossEveryEndpoint() throws Exception {
        long id = createId(otherBearer, "Private", "MONEY", "BANK", "42");
        mvc.perform(get(PATH).header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(0));
        for (String suffix : new String[]{"", "/balance", "/statement"}) {
            mvc.perform(get(PATH + "/" + id + suffix).header("Authorization", bearer))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("ACCOUNT_NOT_FOUND"));
        }
        mvc.perform(put(PATH + "/" + id).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Stolen\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(patch(PATH + "/" + id + "/archive").header("Authorization", bearer)).andExpect(status().isNotFound());
        mvc.perform(patch(PATH + "/" + id + "/restore").header("Authorization", bearer)).andExpect(status().isNotFound());
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT name FROM accounts WHERE id = ?", String.class, id)).isEqualTo("Private");
    }

    @Test
    void concurrentDuplicateNamesDoNotCreateTwoAccounts() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Integer> first = executor.submit(() -> {
                start.await();
                return create(bearer, "Shared", "MONEY", "CASH", "0").andReturn().getResponse().getStatus();
            });
            Future<Integer> second = executor.submit(() -> {
                start.await();
                return create(bearer, "SHARED", "MONEY", "BANK", "0").andReturn().getResponse().getStatus();
            });
            start.countDown();
            assertThat(java.util.List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(201, 409);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM accounts", Integer.class)).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    private ResultActions balance(long id) throws Exception {
        return mvc.perform(get(PATH + "/" + id + "/balance").header("Authorization", bearer)).andExpect(status().isOk());
    }

    private long createId(String authorization, String name, String group, String type, String amount) throws Exception {
        MvcResult result = create(authorization, name, group, type, amount).andExpect(status().isCreated()).andReturn();
        return mapper.readTree(result.getResponse().getContentAsString()).path("data").path("id").asLong();
    }

    private ResultActions create(String authorization, String name, String group, String type, String amount) throws Exception {
        return mvc.perform(post(PATH).header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(request(name, group, type, amount))));
    }

    private Map<String, Object> request(String name, String group, String type, String amount) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("name", name);
        request.put("accountGroup", group);
        if (type != null) {
            request.put("accountType", type);
        }
        request.put("openingBalance", new BigDecimal(amount));
        return request;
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
}