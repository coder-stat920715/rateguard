package com.rateguard.ratelimitconfig.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "subscription_plans")
public class SubscriptionPlan {

    @Id
    private String code;
    @Column(name = "display_name", nullable = false)
    private String displayName;
    private String description;
    private boolean enabled;

    protected SubscriptionPlan() {
    }

    public void update(String displayName, String description, boolean enabled) {
        this.displayName = displayName;
        this.description = description;
        this.enabled = enabled;
    }

    public String getCode() { return code; }
    public String getDisplayName() { return displayName; }
    public String getDescription() { return description; }
    public boolean isEnabled() { return enabled; }
}
