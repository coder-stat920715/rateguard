package com.rateguard.ratelimitconfig.web;

import com.rateguard.common.ratelimit.Algorithm;
import com.rateguard.common.ratelimit.Scope;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * @param scope        optional: defaults to USER when plan or api is given, otherwise GLOBAL
 * @param capacity     bucket size (bucket algorithms) or requests per window (window algorithms)
 * @param refillRate   tokens/units per {@code timeUnit}; required for TOKEN_BUCKET / LEAKY_BUCKET / LEAKY_BUCKET_QUEUE
 * @param windowAmount window length in {@code timeUnit}s (default 1); used by the window algorithms
 */
public record PolicyRequest(
        Scope scope,
        @Pattern(regexp = "BASIC|PREMIUM|ENTERPRISE", message = "plan must be BASIC, PREMIUM or ENTERPRISE") String plan,
        @Pattern(regexp = "[a-z0-9-]{1,48}", message = "api must be lower-case letters, digits or '-'") String api,
        @Size(max = 64) String tenant,
        @NotNull Algorithm algorithm,
        @Positive long capacity,
        @PositiveOrZero Double refillRate,
        RateTimeUnit timeUnit,
        @Positive Integer windowAmount,
        Boolean enabled) {
}
