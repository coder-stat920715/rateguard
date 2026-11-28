package com.rateguard.apigateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ApiNamesTest {
    @Test
    void mapsPathsToABoundedSetOfNames() {
        assertThat(ApiNames.fromPath("/auth/login")).isEqualTo("auth");
        assertThat(ApiNames.fromPath("/api/orders/42")).isEqualTo("orders");
        assertThat(ApiNames.fromPath("/api/payments")).isEqualTo("payments");
        assertThat(ApiNames.fromPath("/admin/rate-limits/3")).isEqualTo("config");
        assertThat(ApiNames.fromPath("/admin/stats/summary")).isEqualTo("stats");
        assertThat(ApiNames.fromPath("/users/me")).isEqualTo("users");
        assertThat(ApiNames.fromPath("/anything/else/1234")).isEqualTo("other");
        assertThat(ApiNames.serviceFor("payments")).isEqualTo("payment-service");
    }
}
