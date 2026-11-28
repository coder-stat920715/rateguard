package com.rateguard.common.ratelimit;

/**
 * Builds Redis keys: {@code rg:{tenant:scope:subject}:api:algo}.
 *
 * <p>The braces form a Redis Cluster hash tag, so every key of one subject (all APIs, all algorithms)
 * lands in the same slot and can be used together in one Lua script.
 */
public final class RedisKeyBuilder {

    private static final String PREFIX = "rg";

    private RedisKeyBuilder() {
    }

    public static String build(RateLimitKey key, Algorithm algorithm) {
        return base(key, algorithm);
    }

    private static String base(RateLimitKey key, Algorithm algorithm) {
        return PREFIX + ":{" + clean(key.tenant()) + ":" + key.scope().code() + ":" + clean(key.subjectId()) + "}:"
                + clean(key.api()) + ":" + algorithm.code();
    }

    /** Prevents user-controlled values from injecting key separators or hash-tag braces. */
    static String clean(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            sb.append(Character.isLetterOrDigit(c) || c == '-' || c == '_' || c == '.' ? c : '_');
        }
        return sb.toString();
    }
}
