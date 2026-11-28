package com.rateguard.ratelimitconfig.domain;

import org.springframework.data.jpa.repository.JpaRepository;

public interface PlanRepository extends JpaRepository<SubscriptionPlan, String> {
}
