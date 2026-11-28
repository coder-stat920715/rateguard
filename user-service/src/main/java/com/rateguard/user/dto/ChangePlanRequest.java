package com.rateguard.user.dto;

import com.rateguard.user.domain.Plan;
import jakarta.validation.constraints.NotNull;

public record ChangePlanRequest(@NotNull Plan plan) {
}
