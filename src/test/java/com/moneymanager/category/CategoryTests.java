package com.moneymanager.category;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moneymanager.category.entity.CategoryType;
import com.moneymanager.category.service.CategoryService;
import com.moneymanager.category.service.DefaultCategoryService;
import com.moneymanager.common.exception.ApiException;
import com.moneymanager.common.exception.ErrorCode;
import com.moneymanager.security.JwtService;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import java.time.Instant;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CategoryTests {
    private static final String PATH = "/api/v1/categories";
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwords;
    @Autowired private JwtService jwt;
    @Autowired private CategoryService service;
    @Autowired private DefaultCategoryService defaults;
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
    void cleanCategories() {
        jdbc.update("DELETE FROM categories");
    }

    @Test
    void initializationIsIdempotentAndDoesNotReactivateCategories() {
        defaults.initializeDefaults(firstUser.getId());
        jdbc.update("UPDATE categories SET status = 'INACTIVE' WHERE user_id = ? AND type = 'EXPENSE' AND name = 'Food'",
                firstUser.getId());
        defaults.initializeDefaults(firstUser.getId());
        defaults.initializeDefaults(secondUser.getId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM categories WHERE user_id = ?", Integer.class, firstUser.getId())).isEqualTo(14);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM categories WHERE user_id = ?", Integer.class, secondUser.getId())).isEqualTo(14);
        assertThat(jdbc.queryForObject("SELECT status FROM categories WHERE user_id = ? AND name = 'Food'", String.class,
                firstUser.getId())).isEqualTo("INACTIVE");
        assertThat(jdbc.queryForList("SELECT name FROM categories WHERE user_id = ? AND type = 'EXPENSE'", String.class,
                firstUser.getId())).containsExactlyInAnyOrder("Food", "Grocery", "Transportation", "Shopping", "Rent",
                "Medical", "Education", "Bills", "Entertainment", "Other");
        assertThat(jdbc.queryForList("SELECT name FROM categories WHERE user_id = ? AND type = 'INCOME'", String.class,
                firstUser.getId())).containsExactlyInAnyOrder("Salary", "Business", "Interest", "Other");
    }

        @Test
        void concurrentInitializationDoesNotCreateDuplicates() throws Exception {
                ExecutorService executor = Executors.newFixedThreadPool(2);
                CountDownLatch start = new CountDownLatch(1);
                try {
                        Future<?> first = executor.submit(() -> {
                                start.await();
                                defaults.initializeDefaults(firstUser.getId());
                                return null;
                        });
                        Future<?> second = executor.submit(() -> {
                                start.await();
                                defaults.initializeDefaults(firstUser.getId());
                                return null;
                        });
                        start.countDown();
                        first.get(20, TimeUnit.SECONDS);
                        second.get(20, TimeUnit.SECONDS);
                        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM categories WHERE user_id = ?", Integer.class,
                                        firstUser.getId())).isEqualTo(14);
                } finally {
                        executor.shutdownNow();
                }
        }

    @Test
    void createUpdateAndDuplicateRulesAreTypeAndUserScoped() throws Exception {
        long expense = createId(bearer, " Food ", "EXPENSE");
        create(bearer, "food", "EXPENSE").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("CATEGORY_NAME_ALREADY_EXISTS"));
        create(bearer, "Food", "INCOME").andExpect(status().isCreated());
        create(otherBearer, "Food", "EXPENSE").andExpect(status().isCreated());
        mvc.perform(get(PATH + "/" + expense).header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.name").value("Food"))
                .andExpect(jsonPath("$.data.type").value("EXPENSE"))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.createdAt").isNotEmpty())
                .andExpect(jsonPath("$.data.updatedAt").isNotEmpty());
        update(expense, bearer, "food", "INCOME").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("CATEGORY_NAME_ALREADY_EXISTS"));
        update(expense, bearer, "Commissions", "INCOME").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Commissions"))
                .andExpect(jsonPath("$.data.type").value("INCOME"));
    }

    @Test
    void validatesNameTypeAndRejectsOwnershipOrStatusFields() throws Exception {
        create(bearer, " ", "EXPENSE").andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.name").isNotEmpty());
        create(bearer, "x".repeat(101), "EXPENSE").andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.name").isNotEmpty());
        create(bearer, "Name", "INVALID").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("INVALID_CATEGORY_TYPE"))
                .andExpect(jsonPath("$.errors.type").isNotEmpty());
        mvc.perform(post(PATH).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Name\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_CATEGORY_TYPE"));
        mvc.perform(post(PATH).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Name\",\"type\":42}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.type").value("Category type must be a string"));
        mvc.perform(post(PATH).header("Authorization", bearer).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("name", "Name", "type", "EXPENSE",
                                "userId", secondUser.getId(), "status", "ACTIVE"))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.userId").isNotEmpty())
                .andExpect(jsonPath("$.errors.status").isNotEmpty());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM categories", Integer.class)).isZero();
    }

    @Test
    void inactiveCategoriesRemainReadableButCannotBeUsedInNewTransactions() throws Exception {
        long id = createId(bearer, "Old", "EXPENSE");
        mvc.perform(patch(PATH + "/" + id + "/activate").header("Authorization", bearer))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("CATEGORY_ALREADY_ACTIVE"));
        mvc.perform(patch(PATH + "/" + id + "/deactivate").header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("INACTIVE"));
        mvc.perform(patch(PATH + "/" + id + "/deactivate").header("Authorization", bearer))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("CATEGORY_ALREADY_INACTIVE"));
        create(bearer, "old", "EXPENSE").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("CATEGORY_NAME_ALREADY_EXISTS"));
        mvc.perform(get(PATH + "/" + id).header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Old")).andExpect(jsonPath("$.data.status").value("INACTIVE"));
        assertThatThrownBy(() -> transactions.execute(status -> service.lockActiveCategory(firstUser.getId(), id, CategoryType.EXPENSE)))
                .isInstanceOfSatisfying(ApiException.class,
                        exception -> assertThat(exception.getCode()).isEqualTo(ErrorCode.CATEGORY_INACTIVE));
        mvc.perform(delete(PATH + "/" + id).header("Authorization", bearer)).andExpect(status().isMethodNotAllowed());
        mvc.perform(patch(PATH + "/" + id + "/activate").header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ACTIVE"));
        Long activeId = transactions.execute(status -> service.lockActiveCategory(firstUser.getId(), id, CategoryType.EXPENSE).getId());
        assertThat(activeId).isEqualTo(id);
        assertThatThrownBy(() -> transactions.execute(status -> service.lockActiveCategory(firstUser.getId(), id, CategoryType.INCOME)))
                .isInstanceOfSatisfying(ApiException.class,
                        exception -> assertThat(exception.getCode()).isEqualTo(ErrorCode.INVALID_CATEGORY_TYPE));
    }

    @Test
    void listsFiltersAndPaginatesWithSafeSorting() throws Exception {
        createId(bearer, "Alpha", "EXPENSE");
        createId(bearer, "Beta", "EXPENSE");
        long inactive = createId(bearer, "Gamma", "EXPENSE");
        createId(bearer, "100% Growth", "INCOME");
        createId(bearer, "100X Growth", "INCOME");
        createId(otherBearer, "Other user", "EXPENSE");
        mvc.perform(patch(PATH + "/" + inactive + "/deactivate").header("Authorization", bearer)).andExpect(status().isOk());
        mvc.perform(get(PATH).header("Authorization", bearer).param("type", "EXPENSE").param("status", "ACTIVE")
                        .param("sortBy", "name").param("sortDirection", "asc").param("page", "1").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(2))
                .andExpect(jsonPath("$.data.totalPages").value(2)).andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.items[0].name").value("Beta"));
        mvc.perform(get(PATH).header("Authorization", bearer).param("status", "INACTIVE").param("search", "amm"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.items[0].name").value("Gamma"));
        mvc.perform(get(PATH).header("Authorization", bearer).param("search", "%"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.items[0].name").value("100% Growth"));
        mvc.perform(get(PATH).header("Authorization", bearer).param("sortBy", "user.passwordHash"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(PATH).header("Authorization", bearer).param("size", "101"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(PATH).header("Authorization", bearer).param("type", "INVALID"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("INVALID_CATEGORY_TYPE"));
    }

    @Test
    void categoryEndpointsNeverExposeAnotherUsersCategory() throws Exception {
        long id = createId(otherBearer, "Private", "EXPENSE");
        mvc.perform(get(PATH).header("Authorization", bearer).param("userId", secondUser.getId().toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(0));
        mvc.perform(get(PATH + "/" + id).header("Authorization", bearer))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("CATEGORY_NOT_FOUND"));
        update(id, bearer, "Stolen", "EXPENSE").andExpect(status().isNotFound());
        mvc.perform(patch(PATH + "/" + id + "/deactivate").header("Authorization", bearer)).andExpect(status().isNotFound());
        mvc.perform(patch(PATH + "/" + id + "/activate").header("Authorization", bearer)).andExpect(status().isNotFound());
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT name FROM categories WHERE id = ?", String.class, id)).isEqualTo("Private");
    }

    @Test
    void concurrentDuplicateRequestsCreateOnlyOneCategory() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Integer> first = executor.submit(() -> {
                start.await();
                return create(bearer, "Shared", "EXPENSE").andReturn().getResponse().getStatus();
            });
            Future<Integer> second = executor.submit(() -> {
                start.await();
                return create(bearer, "shared", "EXPENSE").andReturn().getResponse().getStatus();
            });
            start.countDown();
            assertThat(List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(201, 409);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM categories", Integer.class)).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    private long createId(String authorization, String name, String type) throws Exception {
        MvcResult result = create(authorization, name, type).andExpect(status().isCreated()).andReturn();
        return mapper.readTree(result.getResponse().getContentAsString()).path("data").path("id").asLong();
    }

    private ResultActions create(String authorization, String name, String type) throws Exception {
        return mvc.perform(post(PATH).header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("name", name, "type", type))));
    }

    private ResultActions update(long id, String authorization, String name, String type) throws Exception {
        return mvc.perform(put(PATH + "/" + id).header("Authorization", authorization).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("name", name, "type", type))));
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