package com.rateguard.ratelimitconfig.domain;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface PolicyVersionRepository extends JpaRepository<PolicyVersion, Integer> {

    /** Row lock: concurrent admin changes queue up, so versions are strictly sequential. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from PolicyVersion v where v.id = 1")
    PolicyVersion lockCurrent();

    @Query("select v.version from PolicyVersion v where v.id = 1")
    long currentVersion();
}
