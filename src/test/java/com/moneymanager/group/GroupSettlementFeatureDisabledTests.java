package com.moneymanager.group;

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
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = "app.features.group-settlements=false")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GroupSettlementFeatureDisabledTests {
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
    void disabledGateBlocksEverySettlementWriteButKeepsReads() throws Exception {
        User user = GroupIdentityTestSupport.createUser(users, passwords, "+919876543251");
        String bearer = "Bearer " + jwt.createAccessToken(user.getId());
        mvc.perform(post("/api/v1/users/me/group-identity").header("Authorization", bearer)
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(Map.of("username", "alice"))))
                .andExpect(status().isCreated());
        mvc.perform(get("/api/v1/capabilities").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.groupSettlements").value(false))
                .andExpect(jsonPath("$.data.groupFinancials").value(false))
                .andExpect(jsonPath("$.data.groupSharedExpenses").value(true));
        long groupId = mapper.readTree(mvc.perform(post("/api/v1/groups").header("Authorization", bearer)
                        .header("Idempotency-Key", "g-1").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("name", "Trip", "type", "SHARED_EXPENSES",
                                "currency", "INR"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString())
                .path("data").path("id").longValue();
        String base = "/api/v1/groups/" + groupId;
        for (String path : List.of("/settlements", "/settlements/1/confirm", "/settlements/1/reject",
                "/settlements/1/cancel", "/settlements/1/compensations", "/settlement-compensations/1/confirm",
                "/settlement-compensations/1/reject", "/settlement-compensations/1/cancel"))
            mvc.perform(post(base + path).header("Authorization", bearer).header("Idempotency-Key", "k-1")
                            .contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.errorCode").value("FEATURE_DISABLED"));
        mvc.perform(get(base + "/settlements").header("Authorization", bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isEmpty());
    }
}
