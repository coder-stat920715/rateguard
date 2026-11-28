package com.rateguard.apigateway.policy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.rateguard.common.policy.PolicyDto;
import com.rateguard.common.policy.PolicySnapshotDto;
import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.Scope;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;

class PolicyCacheTest {

    final PolicyCache cache = new PolicyCache(new SimpleMeterRegistry());

    static PolicyDto policy(long id, boolean enabled, long capacity, double refill) {
        return new PolicyDto(id, null, Scope.USER, null, null, Algorithm.TOKEN_BUCKET, capacity, refill, 0, enabled, 1);
    }

    @Test
    void startsWithBuiltInDefaultsAtVersionZero() {
        assertThat(cache.current().version()).isZero();
        assertThat(cache.current().policies()).isNotEmpty();
    }

    @Test
    void newerVersionReplacesAndDisabledPoliciesAreDropped() {
        assertThat(cache.replace(new PolicySnapshotDto(3, List.of(policy(1, true, 10, 1), policy(2, false, 10, 1))))).isTrue();
        assertThat(cache.current().version()).isEqualTo(3);
        assertThat(cache.current().policies()).hasSize(1);
    }

    @Test
    void olderOrEqualVersionIsIgnoredSoPoliciesNeverRollBack() {
        cache.replace(new PolicySnapshotDto(5, List.of(policy(1, true, 10, 1))));
        assertThat(cache.replace(new PolicySnapshotDto(5, List.of(policy(9, true, 99, 1))))).isFalse();
        assertThat(cache.replace(new PolicySnapshotDto(4, List.of(policy(9, true, 99, 1))))).isFalse();
        assertThat(cache.current().policies().get(0).dto().id()).isEqualTo(1);
    }

    @Test
    void oneInvalidPolicyRejectsTheWholeSnapshotAndKeepsTheLastGoodOne() {
        cache.replace(new PolicySnapshotDto(2, List.of(policy(1, true, 10, 1))));
        var bad = new PolicySnapshotDto(3, List.of(policy(2, true, 10, 1), policy(3, true, 10, 0)));   // refill 0 is invalid
        assertThatThrownBy(() -> cache.replace(bad)).isInstanceOf(IllegalArgumentException.class);
        assertThat(cache.current().version()).isEqualTo(2);
        assertThat(cache.current().policies()).hasSize(1);
    }
}
