package com.rateguard.common.web;

/**
 * Headers the API gateway sets from the VERIFIED JWT. The gateway strips any client-supplied copy first,
 * so downstream services can rely on them only because the network path guarantees traffic came via the gateway.
 */
public final class TrustedHeaders {
    public static final String USER_ID = "X-User-Id";
    public static final String TENANT_ID = "X-Tenant-Id";
    public static final String USER_PLAN = "X-User-Plan";
    public static final String USER_ROLES = "X-User-Roles";
    public static final String CORRELATION_ID = "X-Correlation-Id";

    private TrustedHeaders() {
    }
}
