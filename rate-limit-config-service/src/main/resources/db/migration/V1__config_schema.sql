CREATE TABLE subscription_plans (
    code         VARCHAR(16)  PRIMARY KEY,
    display_name VARCHAR(64)  NOT NULL,
    description  VARCHAR(255),
    enabled      BOOLEAN      NOT NULL DEFAULT TRUE
);

-- One row. Every policy change increments it inside the same transaction, so versions are gap-free and monotonic.
CREATE TABLE policy_version (
    id      INT    PRIMARY KEY,
    version BIGINT NOT NULL
);

CREATE TABLE rate_limit_policies (
    id                BIGSERIAL        PRIMARY KEY,
    tenant            VARCHAR(64),
    scope             VARCHAR(16)      NOT NULL,
    plan              VARCHAR(16),
    api               VARCHAR(48),
    algorithm         VARCHAR(32)      NOT NULL,
    capacity          BIGINT           NOT NULL CHECK (capacity > 0),
    refill_per_second DOUBLE PRECISION NOT NULL DEFAULT 0,
    window_seconds    BIGINT           NOT NULL DEFAULT 0,
    enabled           BOOLEAN          NOT NULL DEFAULT TRUE,
    version           BIGINT           NOT NULL,
    updated_by        VARCHAR(64)      NOT NULL,
    created_at        TIMESTAMPTZ      NOT NULL,
    updated_at        TIMESTAMPTZ      NOT NULL
);
CREATE INDEX ix_policies_enabled ON rate_limit_policies (enabled);
