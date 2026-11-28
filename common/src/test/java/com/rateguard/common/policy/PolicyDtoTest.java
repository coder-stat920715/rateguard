package com.rateguard.common.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rateguard.common.event.EventType;
import com.rateguard.common.event.RateGuardEvent;
import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.Scope;
import org.junit.jupiter.api.Test;

class PolicyDtoTest {

    @Test
    void validPolicyConvertsToRule() {
        var dto = new PolicyDto(1, null, Scope.USER, "PREMIUM", null, Algorithm.TOKEN_BUCKET, 500, 50, 0, true, 7);
        var rule = dto.toRule();
        assertThat(rule.capacity()).isEqualTo(500);
        assertThat(rule.version()).isEqualTo(7);
    }

    @Test
    void invalidPolicyIsRejectedBeforeItCanReachRedis() {
        var dto = new PolicyDto(1, null, Scope.USER, null, null, Algorithm.TOKEN_BUCKET, 500, 0, 0, true, 1);
        assertThatThrownBy(dto::toRule).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void eventBuilderProducesUniqueIdsAndDefaults() {
        var a = RateGuardEvent.builder(EventType.TRAFFIC_SUMMARY, "gw-1").api("orders").allowed(5).build();
        var b = RateGuardEvent.builder(EventType.TRAFFIC_SUMMARY, "gw-1").build();
        assertThat(a.eventId()).isNotEqualTo(b.eventId());
        assertThat(a.allowed()).isEqualTo(5);
        assertThat(b.activeUsers()).isEmpty();
    }
}
