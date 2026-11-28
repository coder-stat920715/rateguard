package com.rateguard.ratelimitconfig.web;

/** Unit of the rate in a policy request: "refillRate": 50, "timeUnit": "SECONDS" means 50 tokens per second. */
public enum RateTimeUnit {
    SECONDS(1), MINUTES(60), HOURS(3600);

    private final long seconds;

    RateTimeUnit(long seconds) {
        this.seconds = seconds;
    }

    public long seconds() {
        return seconds;
    }
}
