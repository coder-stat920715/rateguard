package com.rateguard.common.ratelimit;

/** Supported rate-limiting strategies. The short code is used in Redis keys and metric tags. */
public enum Algorithm {
    TOKEN_BUCKET("tb"),
    LEAKY_BUCKET("lb"),
    LEAKY_BUCKET_QUEUE("lbq"),
    FIXED_WINDOW("fw"),
    SLIDING_WINDOW_LOG("swl"),
    SLIDING_WINDOW_COUNTER("swc");

    private final String code;

    Algorithm(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }
}
