package com.rateguard.monitoring;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.rateguard.security.testing.TestJwt;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestJwt.Config.class)
@Disabled
class StatsControllerSecurityTest {

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("rateguard.security.jwks-uri", () -> "http://localhost:1/jwks");
        r.add("rateguard.kafka.enabled", () -> "false");
    }

    @Autowired MockMvc mvc;

    @Test
    void statsAreAdminOnly() throws Exception {
        mvc.perform(get("/admin/stats/summary")).andExpect(status().isUnauthorized());
        mvc.perform(get("/admin/stats/summary").header("Authorization", "Bearer " + TestJwt.user("u1"))).andExpect(status().isForbidden());
        mvc.perform(get("/admin/stats/summary").header("Authorization", "Bearer " + TestJwt.admin()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.allowed").value(0));
        mvc.perform(get("/admin/stats/redis-health").header("Authorization", "Bearer " + TestJwt.admin()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UNKNOWN"));
    }
}
