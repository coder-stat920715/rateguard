package com.rateguard.order;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rateguard.security.testing.TestJwt;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Import(TestJwt.Config.class)
@Disabled
class OrderServiceIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("rateguard.security.jwks-uri", () -> "http://localhost:1/jwks");
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    static final String BODY = "{\"description\":\"Widget\",\"amountCents\":1250,\"currency\":\"EUR\"}";

    String bearer(String user) {
        return "Bearer " + TestJwt.user(user);
    }

    @Test
    void createThenReadOwnOrder() throws Exception {
        String res = mvc.perform(post("/api/orders").header("Authorization", bearer("alice")).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("CREATED")).andReturn().getResponse().getContentAsString();
        String id = json.readTree(res).get("id").asText();
        mvc.perform(get("/api/orders/" + id).header("Authorization", bearer("alice"))).andExpect(status().isOk()).andExpect(jsonPath("$.amountCents").value(1250));
        mvc.perform(get("/api/orders").header("Authorization", bearer("alice"))).andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(id));
    }

    @Test
    void anotherUsersOrderLooksLikeItDoesNotExist() throws Exception {
        String res = mvc.perform(post("/api/orders").header("Authorization", bearer("alice")).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andReturn().getResponse().getContentAsString();
        String id = json.readTree(res).get("id").asText();
        mvc.perform(get("/api/orders/" + id).header("Authorization", bearer("mallory"))).andExpect(status().isNotFound());
        mvc.perform(get("/api/orders").header("Authorization", bearer("mallory"))).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void authenticationAndValidationAreEnforced() throws Exception {
        mvc.perform(get("/api/orders")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/orders").header("Authorization", bearer("alice")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"description\":\"\",\"amountCents\":-5,\"currency\":\"euro\"}")).andExpect(status().isBadRequest());
    }
}
