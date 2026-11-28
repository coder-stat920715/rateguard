package com.rateguard.user.dto;

import com.rateguard.user.domain.Plan;
import com.rateguard.user.domain.Role;
import com.rateguard.user.domain.User;
import java.util.UUID;

public record UserResponse(UUID id, String tenantId, String email, Role role, Plan plan) {
    public static UserResponse from(User u) {
        return new UserResponse(u.getId(), u.getTenantId(), u.getEmail(), u.getRole(), u.getPlan());
    }
}
