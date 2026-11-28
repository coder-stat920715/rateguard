package com.rateguard.ratelimitconfig.domain;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "policy_version")
public class PolicyVersion {

    @Id
    private int id;
    private long version;

    protected PolicyVersion() {
    }

    public long increment() {
        return ++version;
    }

    public long getVersion() {
        return version;
    }
}
