package com.rateguard.common.event;

public final class Topics {
    /** Aggregated gateway traffic: summaries, rate-limit-exceeded, quota utilisation. */
    public static final String TRAFFIC = "rateguard.traffic";
    /** Alerts derived by the monitoring service: suspicious traffic, repeated abuse. */
    public static final String ALERTS = "rateguard.alerts";
    /** Administrative policy changes. */
    public static final String POLICY_UPDATES = "rateguard.policy-updates";

    private Topics() {
    }
}
