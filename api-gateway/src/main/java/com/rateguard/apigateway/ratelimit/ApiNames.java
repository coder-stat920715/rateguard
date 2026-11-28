package com.rateguard.apigateway.ratelimit;

/** Maps request paths to a small, fixed set of API names (safe as metric tags and Redis key parts). */
public final class ApiNames {

    private ApiNames() {
    }

    public static String fromPath(String path) {
        if (path.equals("/auth") || path.startsWith("/auth/")) {
            return "auth";
        }
        if (path.startsWith("/api/orders")) {
            return "orders";
        }
        if (path.startsWith("/api/payments")) {
            return "payments";
        }
        if (path.startsWith("/admin/rate-limits") || path.startsWith("/admin/plans")) {
            return "config";
        }
        if (path.startsWith("/admin/stats")) {
            return "stats";
        }
        if (path.startsWith("/users") || path.startsWith("/admin/users")) {
            return "users";
        }
        return "other";
    }

    public static String serviceFor(String api) {
        return switch (api) {
            case "auth", "users" -> "user-service";
            case "orders" -> "order-service";
            case "payments" -> "payment-service";
            case "config" -> "rate-limit-config-service";
            case "stats" -> "monitoring-service";
            default -> "gateway";
        };
    }
}
