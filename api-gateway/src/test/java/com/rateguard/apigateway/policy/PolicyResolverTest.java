package com.rateguard.apigateway.policy;

import static org.assertj.core.api.Assertions.assertThat;

import com.rateguard.common.policy.PolicyDto;
import com.rateguard.common.policy.PolicySnapshotDto;
import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.Scope;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class PolicyResolverTest {

    final PolicyCache cache = new PolicyCache(new SimpleMeterRegistry());
    final PolicyResolver resolver = new PolicyResolver(cache);

    static PolicyDto p(long id, String tenant, Scope scope, String plan, String api, Algorithm a, long cap) {
        return new PolicyDto(id, tenant, scope, plan, api, a, cap, 1, 1, true, 1);
    }

    @Test
    void defaultPoliciesApplyGlobalPlanApiAndIpLimitsToAnAuthenticatedUser() {
        var ctx = new RequestContext("acme", "u1", "PREMIUM", "1.2.3.4", "payments", "payment-service");
        var checks = resolver.resolve(ctx).combinable();
        assertThat(checks).extracting(c -> c.key().scope()).containsExactlyInAnyOrder(Scope.GLOBAL, Scope.USER, Scope.USER, Scope.IP);
        assertThat(checks).extracting(c -> c.rule().capacity()).contains(10_000L, 500L, 10L, 200L);   // global, premium, payments, ip
    }

    @Test
    void anonymousRequestsOnlyGetGlobalAndIpPolicies() {
        var ctx = new RequestContext(null, null, null, "9.9.9.9", "auth", "user-service");
        var checks = resolver.resolve(ctx).combinable();
        assertThat(checks).extracting(c -> c.key().scope()).containsExactlyInAnyOrder(Scope.GLOBAL, Scope.IP, Scope.IP);
        assertThat(checks).allMatch(c -> c.key().tenant().equals("public"));
    }

    @Test
    void policyForAnotherPlanTenantOrApiDoesNotApply() {
        cache.replace(new PolicySnapshotDto(5, List.of(
                p(1, "other-tenant", Scope.USER, null, null, Algorithm.TOKEN_BUCKET, 10),
                p(2, null, Scope.USER, "ENTERPRISE", null, Algorithm.TOKEN_BUCKET, 10),
                p(3, null, Scope.USER, null, "payments", Algorithm.TOKEN_BUCKET, 10))));
        var ctx = new RequestContext("acme", "u1", "BASIC", "1.1.1.1", "orders", "order-service");
        assertThat(resolver.resolve(ctx).isEmpty()).isTrue();
    }

    @Test
    void overlappingPoliciesOnTheSameKeyKeepTheStricterOne() {
        cache.replace(new PolicySnapshotDto(6, List.of(
                p(1, null, Scope.USER, null, null, Algorithm.TOKEN_BUCKET, 500),
                p(2, null, Scope.USER, null, null, Algorithm.TOKEN_BUCKET, 50))));
        var checks = resolver.resolve(new RequestContext("acme", "u1", "BASIC", "1.1.1.1", "orders", "order-service")).combinable();
        assertThat(checks).hasSize(1);
        assertThat(checks.get(0).rule().capacity()).isEqualTo(50);
    }

    @Test
    void queueingLeakyBucketIsKeptOutOfTheAtomicBatch() {
        cache.replace(new PolicySnapshotDto(7, List.of(
                p(1, null, Scope.USER, null, null, Algorithm.LEAKY_BUCKET_QUEUE, 5),
                p(2, null, Scope.GLOBAL, null, null, Algorithm.FIXED_WINDOW, 100))));
        var res = resolver.resolve(new RequestContext("acme", "u1", "BASIC", "1.1.1.1", "orders", "order-service"));
        assertThat(res.combinable()).hasSize(1);
        assertThat(res.queued()).hasSize(1);
    }

    @Test
    void servicePolicyMatchesOnTheMicroserviceName() {
        cache.replace(new PolicySnapshotDto(8, List.of(p(1, null, Scope.SERVICE, null, "payment-service", Algorithm.FIXED_WINDOW, 50))));
        assertThat(resolver.resolve(new RequestContext("a", "u", "BASIC", "1.1.1.1", "payments", "payment-service")).combinable()).hasSize(1);
        assertThat(resolver.resolve(new RequestContext("a", "u", "BASIC", "1.1.1.1", "orders", "order-service")).isEmpty()).isTrue();
    }

    @Test
    void neverMoreThanEightPoliciesAreEnforced() {
        List<PolicyDto> many = new ArrayList<>();
        long id = 1;
        for (Scope scope : Scope.values()) {                       // 8 scopes, each with a distinct Redis key
            many.add(p(id++, null, scope, null, null, Algorithm.FIXED_WINDOW, 100));
        }
        many.add(p(id++, null, Scope.GLOBAL, null, null, Algorithm.SLIDING_WINDOW_COUNTER, 100));   // two extra distinct keys
        many.add(p(id, null, Scope.USER, null, null, Algorithm.SLIDING_WINDOW_LOG, 100));
        cache.replace(new PolicySnapshotDto(10, many));
        var checks = resolver.resolve(new RequestContext("acme", "u1", "BASIC", "1.1.1.1", "orders", "order-service")).combinable();
        assertThat(checks).hasSize(8);
    }
}
