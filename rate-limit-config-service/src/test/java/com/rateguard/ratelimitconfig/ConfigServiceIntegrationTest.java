package com.rateguard.ratelimitconfig;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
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
class ConfigServiceIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("rateguard.security.jwks-uri", () -> "http://localhost:1/jwks");
        r.add("rateguard.security.internal-token", () -> TestJwt.INTERNAL_TOKEN);
        r.add("rateguard.kafka.enabled", () -> "false");
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    static final String PREMIUM = "{\"plan\":\"PREMIUM\",\"algorithm\":\"TOKEN_BUCKET\",\"capacity\":500,\"refillRate\":50,\"timeUnit\":\"SECONDS\",\"enabled\":true}";

    String bearer(String token) {
        return "Bearer " + token;
    }

    long version() throws Exception {
        String res = mvc.perform(get("/internal/policies").header("X-Internal-Token", TestJwt.INTERNAL_TOKEN))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(res).get("version").asLong();
    }

    @Test
    void adminApiIsProtected() throws Exception {
        mvc.perform(get("/admin/rate-limits")).andExpect(status().isUnauthorized());
        mvc.perform(get("/admin/rate-limits").header("Authorization", bearer(TestJwt.user("u1")))).andExpect(status().isForbidden());
        mvc.perform(post("/admin/rate-limits").header("Authorization", bearer(TestJwt.user("u1"))).contentType(MediaType.APPLICATION_JSON).content(PREMIUM))
                .andExpect(status().isForbidden());
        mvc.perform(get("/admin/rate-limits").header("Authorization", bearer(TestJwt.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(org.hamcrest.Matchers.greaterThanOrEqualTo(8)));
    }

    @Test
    void createReadUpdateDeleteWithoutRestart() throws Exception {
        String admin = bearer(TestJwt.admin());
        String created = mvc.perform(post("/admin/rate-limits").header("Authorization", admin).contentType(MediaType.APPLICATION_JSON).content(PREMIUM))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.scope").value("USER")).andExpect(jsonPath("$.refillPerSecond").value(50.0))
                .andExpect(jsonPath("$.updatedBy").value("admin-1")).andReturn().getResponse().getContentAsString();
        long id = json.readTree(created).get("id").asLong();

        mvc.perform(get("/admin/rate-limits/" + id).header("Authorization", admin)).andExpect(status().isOk()).andExpect(jsonPath("$.capacity").value(500));
        mvc.perform(put("/admin/rate-limits/" + id).header("Authorization", admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"plan\":\"PREMIUM\",\"algorithm\":\"TOKEN_BUCKET\",\"capacity\":800,\"refillRate\":80,\"enabled\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.capacity").value(800));
        mvc.perform(delete("/admin/rate-limits/" + id).header("Authorization", admin)).andExpect(status().isNoContent());
        mvc.perform(get("/admin/rate-limits/" + id).header("Authorization", admin)).andExpect(status().isNotFound());
    }

    @Test
    void everyChangeBumpsTheVersionAndTheInternalEndpointReportsIt() throws Exception {
        long before = version();
        String admin = bearer(TestJwt.admin());
        mvc.perform(post("/admin/rate-limits").header("Authorization", admin).contentType(MediaType.APPLICATION_JSON).content(PREMIUM)).andExpect(status().isCreated());
        long after = version();
        assertThat(after).isEqualTo(before + 1);
        mvc.perform(get("/internal/policies").param("sinceVersion", String.valueOf(after)).header("X-Internal-Token", TestJwt.INTERNAL_TOKEN))
                .andExpect(status().isNoContent());
    }

    @Test
    void disabledPoliciesAreNotPublishedToGateways() throws Exception {
        String admin = bearer(TestJwt.admin());
        String body = "{\"api\":\"reports\",\"algorithm\":\"FIXED_WINDOW\",\"capacity\":5,\"timeUnit\":\"SECONDS\",\"enabled\":false}";
        mvc.perform(post("/admin/rate-limits").header("Authorization", admin).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated());
        String snapshot = mvc.perform(get("/internal/policies").header("X-Internal-Token", TestJwt.INTERNAL_TOKEN))
                .andReturn().getResponse().getContentAsString();
        JsonNode policies = json.readTree(snapshot).get("policies");
        for (JsonNode p : policies) {
            assertThat(p.path("api").asText()).isNotEqualTo("reports");
        }
    }

    @Test
    void internalEndpointNeedsTheSharedSecretNotJustAnAdminToken() throws Exception {
        mvc.perform(get("/internal/policies")).andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/policies").header("X-Internal-Token", "wrong")).andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/policies").header("Authorization", bearer(TestJwt.admin()))).andExpect(status().isForbidden());
    }

    @Test
    void invalidConfigurationIsRejectedWith400() throws Exception {
        String admin = bearer(TestJwt.admin());
        for (String bad : new String[] {
                "{\"algorithm\":\"TOKEN_BUCKET\",\"capacity\":0,\"refillRate\":1}",
                "{\"algorithm\":\"TOKEN_BUCKET\",\"capacity\":10}",
                "{\"algorithm\":\"NOT_AN_ALGORITHM\",\"capacity\":10}",
                "{\"plan\":\"GOLD\",\"algorithm\":\"FIXED_WINDOW\",\"capacity\":10}",
                "{\"api\":\"Bad API!\",\"algorithm\":\"FIXED_WINDOW\",\"capacity\":10}"}) {
            mvc.perform(post("/admin/rate-limits").header("Authorization", admin).contentType(MediaType.APPLICATION_JSON).content(bad))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void windowLengthIsConvertedFromTheTimeUnit() throws Exception {
        mvc.perform(post("/admin/rate-limits").header("Authorization", bearer(TestJwt.admin())).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scope\":\"IP\",\"algorithm\":\"SLIDING_WINDOW_COUNTER\",\"capacity\":100,\"timeUnit\":\"MINUTES\",\"windowAmount\":2}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.windowSeconds").value(120));
    }

    @Test
    void subscriptionPlansCanBeListedAndRenamed() throws Exception {
        String admin = bearer(TestJwt.admin());
        mvc.perform(get("/admin/plans").header("Authorization", admin)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3));
        mvc.perform(put("/admin/plans/PREMIUM").header("Authorization", admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"Premium Plus\",\"description\":\"d\",\"enabled\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.displayName").value("Premium Plus"));
    }
}
