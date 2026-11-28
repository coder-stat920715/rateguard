package com.rateguard.apigateway.policy;

import com.rateguard.common.policy.PolicyDto;
import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.Scope;
import java.util.List;

/**
 * Safe built-in policies used until the config service has answered (and kept as the fallback if it never does).
 * They mirror the seed data of rate-limit-config-service. Negative ids mark built-ins.
 */
public final class DefaultPolicies {

    private DefaultPolicies() {
    }

    public static List<PolicyDto> build() {
        return List.of(
                new PolicyDto(-1, null, Scope.GLOBAL, null, null, Algorithm.SLIDING_WINDOW_COUNTER, 10_000, 0, 1, true, 0),
                new PolicyDto(-2, null, Scope.USER, "BASIC", null, Algorithm.TOKEN_BUCKET, 100, 100, 0, true, 0),
                new PolicyDto(-3, null, Scope.USER, "PREMIUM", null, Algorithm.TOKEN_BUCKET, 500, 500, 0, true, 0),
                new PolicyDto(-4, null, Scope.USER, "ENTERPRISE", null, Algorithm.TOKEN_BUCKET, 1000, 1000, 0, true, 0),
                new PolicyDto(-5, null, Scope.USER, null, "payments", Algorithm.SLIDING_WINDOW_LOG, 10, 0, 1, true, 0),
                new PolicyDto(-6, null, Scope.USER, null, "orders", Algorithm.TOKEN_BUCKET, 100, 100, 0, true, 0),
                new PolicyDto(-7, null, Scope.IP, null, null, Algorithm.SLIDING_WINDOW_COUNTER, 200, 0, 1, true, 0),
                new PolicyDto(-8, null, Scope.IP, null, "auth", Algorithm.SLIDING_WINDOW_COUNTER, 20, 0, 60, true, 0));
    }
}
