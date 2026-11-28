package com.rateguard.ratelimitconfig.domain;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PolicyRepository extends JpaRepository<RateLimitPolicy, Long> {
    List<RateLimitPolicy> findByEnabledTrueOrderByIdAsc();
}
