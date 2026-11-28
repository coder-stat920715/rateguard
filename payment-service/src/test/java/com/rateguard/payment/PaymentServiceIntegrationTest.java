package com.rateguard.payment;

import static org.assertj.core.api.Assertions.assertThat;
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
class PaymentServiceIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("rateguard.security.jwks-uri", () -> "http://localhost:1/jwks");
        r.add("payment.simulated-latency-ms", () -> "0");
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    String bearer(String user) {
        return "Bearer " + TestJwt.user(user);
    }

    String pay(String user, String key, long cents) throws Exception {
        return mvc.perform(post("/api/payments").header("Authorization", bearer(user)).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amountCents\":" + cents + ",\"currency\":\"EUR\"}"))
                .andReturn().getResponse().getContentAsString();
    }

    @Test
    void approvesNormalPaymentsAndDeclinesOverTheLimit() throws Exception {
        mvc.perform(post("/api/payments").header("Authorization", bearer("alice")).header("Idempotency-Key", "key-approve-1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"amountCents\":5000,\"currency\":\"EUR\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("APPROVED"));
        mvc.perform(post("/api/payments").header("Authorization", bearer("alice")).header("Idempotency-Key", "key-decline-1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"amountCents\":5000000,\"currency\":\"EUR\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("DECLINED"));
    }

    @Test
    void retryWithTheSameIdempotencyKeyReturnsTheOriginalPaymentInsteadOfChargingTwice() throws Exception {
        String first = pay("alice", "key-replay-01", 1000);
        var replay = mvc.perform(post("/api/payments").header("Authorization", bearer("alice")).header("Idempotency-Key", "key-replay-01")
                .contentType(MediaType.APPLICATION_JSON).content("{\"amountCents\":1000,\"currency\":\"EUR\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(replay).get("id")).isEqualTo(json.readTree(first).get("id"));
    }

    @Test
    void sameKeyFromAnotherUserIsADifferentPayment() throws Exception {
        String a = pay("alice", "shared-key-01", 100);
        String b = pay("bob", "shared-key-01", 100);
        assertThat(json.readTree(a).get("id")).isNotEqualTo(json.readTree(b).get("id"));
    }

    @Test
    void missingKeyUnauthenticatedAndForeignReadsAreRefused() throws Exception {
        mvc.perform(post("/api/payments").header("Authorization", bearer("alice")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"amountCents\":100,\"currency\":\"EUR\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/payments").header("Idempotency-Key", "key-noauth-1").contentType(MediaType.APPLICATION_JSON)
                .content("{\"amountCents\":100,\"currency\":\"EUR\"}")).andExpect(status().isUnauthorized());
        String id = json.readTree(pay("alice", "key-owner-001", 100)).get("id").asText();
        mvc.perform(get("/api/payments/" + id).header("Authorization", bearer("mallory"))).andExpect(status().isNotFound());
        mvc.perform(get("/api/payments/" + id).header("Authorization", bearer("alice"))).andExpect(status().isOk());
    }
}
