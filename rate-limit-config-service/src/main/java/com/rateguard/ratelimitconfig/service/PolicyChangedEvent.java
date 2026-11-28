package com.rateguard.ratelimitconfig.service;

public record PolicyChangedEvent(long version, String action, Long policyId, String admin) {
}
