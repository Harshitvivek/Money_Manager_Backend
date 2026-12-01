package com.moneymanager.personal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moneymanager.security.JwtService;
import com.moneymanager.user.repository.UserRepository;
import java.math.BigDecimal;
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
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = "app.features.personal-operations=false")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PersonalOperationFeatureDisabledTests {
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwords;
    @Autowired private JwtService jwt;
    private String bearer;

    @BeforeEach
    void setUp() {
        PersonalOperationTests.clean(jdbc);
        jdbc.update("DELETE FROM refresh_tokens");
        jdbc.update("DELETE FROM users");
        bearer = "Bearer " + jwt.createAccessToken(PersonalOperationTests.createUser(users, passwords, "+919876543212").getId());
    }

    @AfterEach
    void cleanUp() {
        PersonalOperationTests.clean(jdbc);
    }

    @Test
    void disabledFeatureRejectsWritesWithoutPostingAndReportsCapability() throws Exception {
        Map<String, Object> account = new LinkedHashMap<>();
        account.put("name", "Rahul");
        account.put("accountGroup", "PERSON");
        account.put("openingBalance", BigDecimal.ZERO);
        long person = mapper.readTree(mvc.perform(post("/api/v1/accounts").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(account)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).path("data").path("id").asLong();
        long category = mapper.readTree(mvc.perform(post("/api/v1/categories").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of("name", "Food", "type", "EXPENSE"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).path("data").path("id").asLong();
        mvc.perform(post(PersonalOperationTests.OPERATIONS).header("Authorization", bearer).header("Idempotency-Key", "off")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(PersonalOperationTests.otherPaid("10", person, category))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("FEATURE_DISABLED"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM financial_transactions", Integer.class)).isZero();
        Map<String, Object> change = new LinkedHashMap<>();
        change.put("expectedRevision", 0);
        change.put("reason", "Fix");
        change.put("replacement", PersonalOperationTests.otherPaid("10", person, category));
        mvc.perform(post(PersonalOperationTests.OPERATIONS + "/1/corrections").header("Authorization", bearer)
                        .header("Idempotency-Key", "off-correct").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(change)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("FEATURE_DISABLED"));
        change.remove("replacement");
        mvc.perform(post(PersonalOperationTests.OPERATIONS + "/1/reverse").header("Authorization", bearer)
                        .header("Idempotency-Key", "off-reverse").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(change)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("PERSONAL_OPERATION_NOT_FOUND"));
        mvc.perform(post(PersonalOperationTests.OPERATIONS + "/preview").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(PersonalOperationTests.otherPaid("10", person, category))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("FEATURE_DISABLED"));
        mvc.perform(post(PersonalOperationTests.OPERATIONS + "/1/reverse/preview").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(change)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("PERSONAL_OPERATION_NOT_FOUND"));
        mvc.perform(get("/api/v1/personal-debts").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(0));
        mvc.perform(get("/api/v1/capabilities").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.financialContract").value(2))
                .andExpect(jsonPath("$.data.personalExpenseOperations").value(false))
                .andExpect(jsonPath("$.data.personalDebtPayments").value(true));
    }
}
