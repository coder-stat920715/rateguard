package com.rateguard.apigateway.policy;

/** Who is calling what. Nullable fields mean "unknown / anonymous" and make the matching scopes not apply. */
public record RequestContext(String tenant, String userId, String plan, String ip, String api, String service) {
}
