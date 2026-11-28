INSERT INTO policy_version (id, version) VALUES (1, 1);

INSERT INTO subscription_plans (code, display_name, description) VALUES
 ('BASIC',      'Basic',      'Default plan: 100 requests/second/user'),
 ('PREMIUM',    'Premium',    '500 requests/second/user'),
 ('ENTERPRISE', 'Enterprise', '1000 requests/second/user');

-- Mirrors the gateway's built-in defaults (DefaultPolicies.java)
INSERT INTO rate_limit_policies (tenant, scope, plan, api, algorithm, capacity, refill_per_second, window_seconds, enabled, version, updated_by, created_at, updated_at) VALUES
 (NULL, 'GLOBAL', NULL,         NULL,       'SLIDING_WINDOW_COUNTER', 10000, 0,    1,  TRUE, 1, 'system', now(), now()),
 (NULL, 'USER',   'BASIC',      NULL,       'TOKEN_BUCKET',           100,   100,  0,  TRUE, 1, 'system', now(), now()),
 (NULL, 'USER',   'PREMIUM',    NULL,       'TOKEN_BUCKET',           500,   500,  0,  TRUE, 1, 'system', now(), now()),
 (NULL, 'USER',   'ENTERPRISE', NULL,       'TOKEN_BUCKET',           1000,  1000, 0,  TRUE, 1, 'system', now(), now()),
 (NULL, 'USER',   NULL,         'payments', 'SLIDING_WINDOW_LOG',     10,    0,    1,  TRUE, 1, 'system', now(), now()),
 (NULL, 'USER',   NULL,         'orders',   'TOKEN_BUCKET',           100,   100,  0,  TRUE, 1, 'system', now(), now()),
 (NULL, 'IP',     NULL,         NULL,       'SLIDING_WINDOW_COUNTER', 200,   0,    1,  TRUE, 1, 'system', now(), now()),
 (NULL, 'IP',     NULL,         'auth',     'SLIDING_WINDOW_COUNTER', 20,    0,    60, TRUE, 1, 'system', now(), now());
