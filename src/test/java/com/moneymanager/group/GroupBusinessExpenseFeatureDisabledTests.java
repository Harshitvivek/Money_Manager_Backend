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

@SpringBootTest(properties = "app.features.group-business-expenses=false")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GroupBusinessExpenseFeatureDisabledTests {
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
    void disabledBusinessGateBlocksClaimsButKeepsSharedPostingAndReads() throws Exception {
        User user = GroupIdentityTestSupport.createUser(users, passwords, "+919876543241");
        String bearer = "Bearer " + jwt.createAccessToken(user.getId());
        mvc.perform(post("/api/v1/users/me/group-identity").header("Authorization", bearer)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of("username", "alice"))))
                .andExpect(status().isCreated());
        mvc.perform(get("/api/v1/capabilities").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.groupSharedExpenses").value(true))
                .andExpect(jsonPath("$.data.groupBusinessExpenses").value(false))
                .andExpect(jsonPath("$.data.groupFinancials").value(false));
        long office = group(bearer, "Office", "BUSINESS_EXPENSES").path("id").longValue();
        JsonNode trip = group(bearer, "Trip", "SHARED_EXPENSES");
        // Creating a business group still provisions its business entity, ready for when the gate opens.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM group_business_entities WHERE group_id = ?",
                Integer.class, office)).isEqualTo(1);
        String claim = mapper.writeValueAsString(Map.of("expectedGroupRevision", 0, "amount", 10,
                "transactionDate", "2026-01-10", "description", "Taxi"));

        for (String path : List.of("/expenses", "/expenses/preview"))
            mvc.perform(post("/api/v1/groups/" + office + path).header("Authorization", bearer)
                            .header("Idempotency-Key", "b-1").contentType(MediaType.APPLICATION_JSON).content(claim))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("FEATURE_DISABLED"));
        mvc.perform(get("/api/v1/groups/" + office + "/balances").header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.business.totalLiability").value(0));

        String shared = mapper.writeValueAsString(Map.of("expectedGroupRevision", trip.path("revision").longValue(),
                "amount", 10, "transactionDate", "2026-01-10", "description", "Dinner",
                "split", Map.of("method", "EQUAL", "participants",
                        List.of(Map.of("membershipId", trip.path("myMembership").path("id").longValue())))));
        mvc.perform(post("/api/v1/groups/" + trip.path("id").longValue() + "/expenses").header("Authorization", bearer)
                        .header("Idempotency-Key", "s-1").contentType(MediaType.APPLICATION_JSON).content(shared))
                .andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM group_expenses WHERE expense_kind = 'BUSINESS'",
                Integer.class)).isZero();
    }

    private JsonNode group(String bearer, String name, String type) throws Exception {
        return mapper.readTree(mvc.perform(post("/api/v1/groups").header("Authorization", bearer)
                        .header("Idempotency-Key", "g-" + name).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("name", name, "type", type, "currency", "INR"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).path("data");
    }
}
