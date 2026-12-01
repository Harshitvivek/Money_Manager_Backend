package com.moneymanager.group;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.moneymanager.security.JwtService;
import com.moneymanager.user.GroupIdentityTestSupport;
import com.moneymanager.user.entity.User;
import com.moneymanager.user.repository.UserRepository;
import java.util.List;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = "app.features.group-shared-expenses=false")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GroupExpenseFeatureDisabledTests {
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwords;
    @Autowired private JwtService jwt;

    @BeforeEach
    @AfterEach
    void clean() {
        GroupIdentityTestSupport.clean(jdbc);
    }

    @Test
    void disabledGateBlocksPostingAndPreviewButKeepsReadsAndMembership() throws Exception {
        User user = GroupIdentityTestSupport.createUser(users, passwords, "+919876543240");
        String bearer = "Bearer " + jwt.createAccessToken(user.getId());
        mvc.perform(post("/api/v1/users/me/group-identity").header("Authorization", bearer)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of("username", "alice"))))
                .andExpect(status().isCreated());
        mvc.perform(get("/api/v1/capabilities").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.groupMembership").value(true))
                .andExpect(jsonPath("$.data.groupSharedExpenses").value(false))
                .andExpect(jsonPath("$.data.groupBusinessExpenses").value(true))
                .andExpect(jsonPath("$.data.groupFinancials").value(false));
        JsonNode group = mapper.readTree(mvc.perform(post("/api/v1/groups").header("Authorization", bearer)
                        .header("Idempotency-Key", "g-1").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("name", "Trip", "type", "SHARED_EXPENSES", "currency", "INR"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).path("data");
        long groupId = group.path("id").longValue();
        long me = group.path("myMembership").path("id").longValue();
        String body = mapper.writeValueAsString(Map.of("expectedGroupRevision", 0, "amount", 10,
                "transactionDate", "2026-01-10", "description", "Dinner",
                "split", Map.of("method", "EQUAL", "participants", List.of(Map.of("membershipId", me)))));

        for (String path : List.of("/expenses", "/expenses/preview"))
            mvc.perform(post("/api/v1/groups/" + groupId + path).header("Authorization", bearer)
                            .header("Idempotency-Key", "e-1").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("FEATURE_DISABLED"));
        for (String path : List.of("/expenses", "/positions"))
            mvc.perform(get("/api/v1/groups/" + groupId + path).header("Authorization", bearer))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(0));
        mvc.perform(get("/api/v1/groups/" + groupId + "/balances").header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.expenseCount").value(0));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM group_expenses", Integer.class)).isZero();
    }
}
