package com.rateguard.ratelimitconfig;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.Scope;
import com.rateguard.ratelimitconfig.web.PolicyMapper;
import com.rateguard.ratelimitconfig.web.PolicyRequest;
import com.rateguard.ratelimitconfig.web.RateTimeUnit;
import org.junit.jupiter.api.Test;

class PolicyMapperTest {

    static PolicyRequest req(Scope scope, String plan, String api, Algorithm a, long cap, Double refill, RateTimeUnit unit, Integer window) {
        return new PolicyRequest(scope, plan, api, null, a, cap, refill, unit, window, null);
    }

    @Test
    void specExampleBecomesPerSecondTokenBucket() {
        var c = PolicyMapper.canonical(req(null, "PREMIUM", null, Algorithm.TOKEN_BUCKET, 500, 50.0, RateTimeUnit.SECONDS, null), 1);
        assertThat(c.scope()).isEqualTo(Scope.USER);          // inferred from the plan
        assertThat(c.refillPerSecond()).isEqualTo(50.0);
        assertThat(c.enabled()).isTrue();
    }

    @Test
    void ratesPerMinuteAreConvertedToPerSecond() {
        var c = PolicyMapper.canonical(req(Scope.IP, null, null, Algorithm.LEAKY_BUCKET, 10, 60.0, RateTimeUnit.MINUTES, null), 1);
        assertThat(c.refillPerSecond()).isEqualTo(1.0);
    }

    @Test
    void windowAlgorithmsUseWindowAmountTimesUnit() {
        var c = PolicyMapper.canonical(req(null, null, null, Algorithm.SLIDING_WINDOW_COUNTER, 100, null, RateTimeUnit.MINUTES, 2), 1);
        assertThat(c.windowSeconds()).isEqualTo(120);
        assertThat(c.scope()).isEqualTo(Scope.GLOBAL);
    }

    @Test
    void invalidCombinationsAreRejected() {
        assertThatThrownBy(() -> PolicyMapper.canonical(req(null, null, null, Algorithm.TOKEN_BUCKET, 10, null, null, null), 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PolicyMapper.canonical(req(null, null, null, Algorithm.TOKEN_BUCKET, 10, 0.0, null, null), 1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
