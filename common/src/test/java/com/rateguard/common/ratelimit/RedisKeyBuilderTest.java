package com.rateguard.common.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class RedisKeyBuilderTest {

    @Test
    void buildsKeyWithHashTag() {
        var key = new RateLimitKey("acme", Scope.USER, "u42", "orders");
        assertThat(RedisKeyBuilder.build(key, Algorithm.TOKEN_BUCKET)).isEqualTo("rg:{acme:user:u42}:orders:tb");
    }

    @Test
    void sameSubjectSharesHashTagAcrossApisAndAlgorithms() {
        var a = RedisKeyBuilder.build(new RateLimitKey("t", Scope.USER, "u1", "orders"), Algorithm.TOKEN_BUCKET);
        var b = RedisKeyBuilder.build(new RateLimitKey("t", Scope.USER, "u1", "payments"), Algorithm.SLIDING_WINDOW_LOG);
        assertThat(a.substring(0, a.indexOf('}'))).isEqualTo(b.substring(0, b.indexOf('}')));
    }

    @Test
    void maliciousSubjectCannotInjectSeparatorsOrBraces() {
        var key = new RateLimitKey("acme", Scope.USER, "x}:admin:{y", "orders");
        String built = RedisKeyBuilder.build(key, Algorithm.FIXED_WINDOW);
        assertThat(built).isEqualTo("rg:{acme:user:x__admin__y}:orders:fw");
        assertThat(built.chars().filter(c -> c == '{').count()).isEqualTo(1);
    }

    @Test
    void ruleValidationRejectsBadConfig() {
        assertThatThrownBy(() -> new RateLimitRule(Scope.USER, Algorithm.TOKEN_BUCKET, 100, 0, 0, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RateLimitRule(Scope.USER, Algorithm.FIXED_WINDOW, 100, 0, 0, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RateLimitRule(Scope.USER, Algorithm.FIXED_WINDOW, 0, 0, 1, 1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
