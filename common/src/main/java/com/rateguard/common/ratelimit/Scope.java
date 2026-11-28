package com.rateguard.common.ratelimit;

/** The dimension a limit applies to. Bounded set, so safe as a metric tag. */
public enum Scope {
    GLOBAL, TENANT, PLAN, CUSTOMER, USER, IP, API, SERVICE;

    public String code() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
