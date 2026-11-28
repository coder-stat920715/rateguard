package com.rateguard.user.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Disabled
class UserServiceIntegrationTest {

    static final String ADMIN_EMAIL = "admin@rateguard.test";
    static final String ADMIN_PASSWORD = "admin-password-123";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("rateguard.jwt.allow-ephemeral-key", () -> "true");
        r.add("rateguard.bootstrap.admin-email", () -> ADMIN_EMAIL);
        r.add("rateguard.bootstrap.admin-password", () -> ADMIN_PASSWORD);
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JwtDecoder decoder;

    private String body(String email, String password) throws Exception {
        return json.writeValueAsString(java.util.Map.of("email", email, "password", password));
    }

    private String login(String email, String password) throws Exception {
        String res = mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON).content(body(email, password)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode n = json.readTree(res);
        return n.get("accessToken").asText();
    }

    @Test
    void registerIgnoresClientSuppliedPlanAndRole() throws Exception {
        String payload = "{\"email\":\"mallory@x.com\",\"password\":\"password-123456\",\"plan\":\"ENTERPRISE\",\"role\":\"ADMIN\"}";
        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.plan").value("BASIC"))
                .andExpect(jsonPath("$.role").value("USER"));
    }

    @Test
    void duplicateEmailAndWeakPasswordAreRejected() throws Exception {
        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON).content(body("dup@x.com", "password-123456")))
                .andExpect(status().isCreated());
        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON).content(body("DUP@x.com", "password-123456")))
                .andExpect(status().isConflict());
        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON).content(body("weak@x.com", "short")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void loginThenAccessProfileAndTokenCarriesClaims() throws Exception {
        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON).content(body("bob@x.com", "password-123456")))
                .andExpect(status().isCreated());
        String token = login("bob@x.com", "password-123456");
        assertThat(decoder.decode(token).getClaimAsString("plan")).isEqualTo("BASIC");
        mvc.perform(get("/users/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.email").value("bob@x.com"));
    }

    @Test
    void wrongPasswordGives401() throws Exception {
        mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON).content(body(ADMIN_EMAIL, "wrong-password-1")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void missingOrTamperedTokenGives401() throws Exception {
        mvc.perform(get("/users/me")).andExpect(status().isUnauthorized());
        String token = login(ADMIN_EMAIL, ADMIN_PASSWORD);
        String tampered = token.substring(0, token.length() - 4) + (token.endsWith("AAAA") ? "BBBB" : "AAAA");
        mvc.perform(get("/users/me").header("Authorization", "Bearer " + tampered))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.message").value("Invalid or expired token"));
    }

    @Test
    void normalUserCannotUseAdminApiButAdminCan() throws Exception {
        String reg = mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON).content(body("carol@x.com", "password-123456")))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = json.readTree(reg).get("id").asText();
        String userToken = login("carol@x.com", "password-123456");
        String adminToken = login(ADMIN_EMAIL, ADMIN_PASSWORD);

        mvc.perform(put("/admin/users/" + id + "/plan").header("Authorization", "Bearer " + userToken)
                .contentType(MediaType.APPLICATION_JSON).content("{\"plan\":\"ENTERPRISE\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/admin/users/" + id + "/plan").header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON).content("{\"plan\":\"PREMIUM\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.plan").value("PREMIUM"));

        assertThat(decoder.decode(login("carol@x.com", "password-123456")).getClaimAsString("plan")).isEqualTo("PREMIUM");
    }

    @Test
    void jwksPublishesPublicKeyOnly() throws Exception {
        String res = mvc.perform(get("/.well-known/jwks.json")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode key = json.readTree(res).get("keys").get(0);
        assertThat(key.get("kty").asText()).isEqualTo("RSA");
        assertThat(key.has("n")).isTrue();
        assertThat(key.has("d")).isFalse();
        assertThat(key.has("p")).isFalse();
    }
}
