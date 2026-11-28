# RateGuard: Distributed API Rate Limiting Platform

A microservices reference implementation of enterprise API rate limiting (banking / insurance / payments style):
Spring Cloud Gateway enforcing per-user, per-IP, per-API, per-plan, per-tenant and global limits with five Redis-Lua
algorithms, dynamic policies, Kafka events, Prometheus/Grafana monitoring and a React admin console.

> **Read this first: what has and has not been verified.** See [Verification status](#verification-status). The Lua scripts,
> the React build, the YAML/JSON/XML files and parts of the Java logic were executed or built. The Spring Boot modules and
> every JUnit/Testcontainers test were written but **not compiled or run** (the authoring sandbox could not reach Maven Central
> or Docker). Run `mvn clean verify` first and expect to fix small things.

## 1. Business problem

An API that is open to every client fails in three ways: one abusive or buggy client starves everyone else; a credential-stuffing
bot hammers login; and a payment endpoint is driven at a rate the downstream processor cannot absorb. The fixes are different:

| Control | Why it exists |
|---|---|
| **Global limit** | Protects the platform as a whole, but alone it lets one heavy user consume everybody's share |
| **Per-user limit** | Fairness and abuse containment: one user cannot exhaust the global budget |
| **Per-plan limit** | Commercial tiers: BASIC 100/s, PREMIUM 500/s, ENTERPRISE 1000/s per user |
| **Per-IP limit** | Protects anonymous endpoints (login, registration) where there is no user yet |
| **Per-API limit** | Payments get 10/s/user, orders 100/s/user: critical APIs are protected harder |
| **Per-tenant / per-service** | Multi-tenant isolation and protection of one microservice |

A request must pass **all** applicable policies before it is routed.

## 2. Architecture

```mermaid
flowchart LR
  C[Client / React console] -->|HTTPS + JWT| G1[api-gateway x N]
  G1 -->|1 atomic Lua call per request| R[(Redis 7)]
  G1 -->|routes| O[order-service]
  G1 --> P[payment-service]
  G1 --> U[user-service]
  G1 --> CFG[rate-limit-config-service]
  G1 --> M[monitoring-service]
  U -->|JWKS: public key| G1
  CFG --> PG[(PostgreSQL: one schema per service)]
  U --> PG
  O --> PG
  P --> PG
  CFG -->|policy-updates| K{{Kafka}}
  K -->|every gateway has its own consumer group| G1
  CFG -.->|GET /internal/policies, shared secret| G1
  G1 -.->|aggregated events, async, never blocking| K
  K --> M
  M -->|alerts| K
  G1 -->|/actuator/prometheus| PR[Prometheus] --> GR[Grafana]
```

**Request path (one Redis round trip):**
1. Spring Security verifies the JWT (RS256, signature, expiry, issuer). The user id, tenant and plan come **only** from the verified token.
2. `IdentityHeadersFilter` strips any client-sent `X-User-Id`/`X-Tenant-Id`/`X-User-Plan`/`X-User-Roles` and sets them from the token.
3. `RateLimitGlobalFilter` resolves the applicable policies (`PolicyResolver`), then `GuardedRateLimiter` evaluates **all of them in one atomic Lua script**.
4. Allowed: `X-RateLimit-*` headers are added and the request is routed. Rejected: `429` JSON. Limiter down: the per-API fail-open / fail-closed policy applies.

### Components

| Module | Responsibility |
|---|---|
| `common` | Framework-free contracts: `RateLimiter`, rules, keys, `RedisKeyBuilder`, **the Lua scripts**, policy DTOs, event envelope |
| `service-security` | Shared JWT resource-server config for servlet services (roles, `/admin/**`, `/internal/**`, JSON 401/403) |
| `api-gateway` | Authentication, routing, policy cache, limiters, circuit breaker/bulkhead, 429 handling, metrics, Kafka events |
| `user-service` | Registration, login, RS256 JWT issuing, JWKS, plan assignment (BASIC / PREMIUM / ENTERPRISE) |
| `rate-limit-config-service` | Policy CRUD with versioning, plan catalogue, internal snapshot endpoint, change announcements |
| `order-service` | Orders (owner-scoped), the "high-volume" API |
| `payment-service` | Payment **simulation**, idempotent per `Idempotency-Key`, stricter limits |
| `monitoring-service` | Consumes events, rolling statistics, abuse detection, alerts, stats API for the console |
| `dashboard` | React console: traffic dashboard + policy administration |

## 3. Rate-limiting algorithms

All implement `RateLimiter` and run as a single Redis Lua script (atomic across every gateway instance; time from Redis `TIME`).

| Algorithm | Code | State per key | Accuracy | Bursts | Notes |
|---|---|---|---|---|---|
| Token bucket | `TOKEN_BUCKET` (`tb`) | hash: tokens, ts | exact | **allowed** up to capacity, then sustained refill rate | default for per-user plan limits |
| Leaky bucket (meter) | `LEAKY_BUCKET` (`lb`) | hash: level, ts | exact | tolerated up to capacity | admits exactly what a token bucket admits (mirror image) |
| Leaky bucket (queue) | `LEAKY_BUCKET_QUEUE` (`lbq`) | 1 string: next free slot | exact | **smoothed**: released at a constant rate | returns a delay; gateway holds the request; full queue rejects |
| Fixed window | `FIXED_WINDOW` (`fw`) | hash: start, count | per window | **up to 2x the limit at a window boundary** | cheapest |
| Sliding window log | `SLIDING_WINDOW_LOG` (`swl`) | sorted set, 1 entry per accepted request | exact | none beyond the limit | memory O(limit): use for small limits (payments) |
| Sliding window counter | `SLIDING_WINDOW_COUNTER` (`swc`) | hash: start, cur, prev | approximate | boundary spike removed | O(1) memory: default for high-volume limits |

Measured on a real Redis 7.0.15 (see [docs/ALGORITHM_COMPARISON.md](docs/ALGORITHM_COMPARISON.md)): 10 requests just before and 10 just after a
window edge with a limit of 10 let **20** through the fixed window, **10** through the log and **10** through the counter. After an end-of-window
burst the counter admitted 5 extra requests mid-window (it assumes the previous window was evenly spread); the log admitted 0.

### Combined policies: atomic, never half-consumed

Checking policies one by one is wrong: a request rejected by the *global* policy would already have burned a token from the *user's* bucket.
`multi_policy.lua` checks every policy first (read-only) and commits all of them only if all pass. Measured: the naive sequential approach
leaked a user token when the global limit rejected; the atomic script left the user's bucket untouched, and under 1000 concurrent requests
`sum(per-user counters) == global counter == allowed`. Requires all keys on one Redis node (standalone/Sentinel); on Redis Cluster the keys of
different subjects hash to different slots and Redis answers `CROSSSLOT`, which is surfaced as a clear error. The queueing leaky bucket returns
a delay, so it is evaluated separately (documented trade-off: it can consume quota in the batch and then be rejected by the queue).

## 4. Redis key design

```
rg:{<tenant>:<scope>:<subject>}:<api>:<algo>
rg:{acme:user:6f1c...}:orders:tb          token bucket, user 6f1c on the orders API
rg:{acme:user:6f1c...}:payments:swl       sliding window log, same user, payments API
rg:{public:ip:203.0.113.9}:auth:swc       per-IP limit on the login API (anonymous callers)
rg:{acme:global:app}:all:fw               global counter
```
* `{...}` is a Redis Cluster **hash tag**: everything about one subject lands in one slot.
* Every component is sanitised (`{ } :` and spaces become `_`) so a hostile user id cannot inject separators or a different hash tag.
* Every key has a TTL tied to its own semantics (time-to-full, window length, queue drain time) and is expired by Redis itself; state that has
  expired is equivalent to "no key", so expiry never loses live information. No cleanup job exists or is needed.
* Fixed window stores the window start **inside** the key's value instead of in the key name, so all gateways derive the same window from Redis `TIME`
  and there is one key per subject.
* Horizontal scaling does not multiply quota because state is in Redis and decisions are made by one atomic script (tests: 4 gateway instances share one quota).

## 5. Security

* JWT RS256, 15-minute access tokens (`sub`, `tenant`, `plan`, `roles`, `jti`, `iss`); the user-service publishes the **public** key at `/.well-known/jwks.json`.
* Invalid, expired, tampered, foreign-key and wrong-issuer tokens all get a generic `401` ("Invalid or expired token"); no detail leaks.
* A client-supplied `X-User-Id` is never trusted: it is stripped and replaced from the verified token.
* Registration cannot choose a plan, role or tenant; only an ADMIN changes a plan (`PUT /admin/users/{id}/plan`).
* `/admin/**` requires `ROLE_ADMIN` at the gateway **and** in each service; `/internal/**` requires a shared secret and is never routed.
* Per-IP limits trust `X-Forwarded-For` only from configured trusted proxies (`RATEGUARD_TRUSTED_PROXIES`).
* Events and metrics contain no raw IPs, e-mail addresses or tokens (user ids appear only as a 12-character hash); metric tags come from small fixed sets.

## 6. HTTP behaviour

Rejected request:
```json
{ "timestamp": "2026-11-27T10:00:00Z", "status": 429, "error": "Too Many Requests",
  "message": "API rate limit exceeded", "path": "/api/orders", "retryAfterSeconds": 1 }
```
Headers on every limited route: `X-RateLimit-Limit`, `X-RateLimit-Remaining`, `X-RateLimit-Reset` (epoch seconds), the IETF-draft
`RateLimit-Limit`, `RateLimit-Remaining`, `RateLimit-Reset` (delta seconds), and `Retry-After` on 429. Headers describe the **most restrictive** policy.
`X-RateLimit-Status: degraded` means Redis could not be consulted and the failure policy decided. Fail-closed answers **503** (not 429: the client did nothing wrong).

## 7. Running it

Prerequisites: Docker + Docker Compose, JDK 21 and Maven (for local builds/tests), Node 20+ (dashboard dev).

```bash
cp .env.example .env                       # change EVERY value (secrets are never hardcoded)
sh deploy/scripts/gen-jwt-key.sh           # RS256 signing key -> deploy/secrets/ (git-ignored)
docker compose --env-file .env -f deploy/docker-compose.yml up -d --build
docker compose -f deploy/docker-compose.yml ps    # wait until every service is healthy
```
Entry points: gateway `http://localhost:8080`, console `http://localhost:8088`, Grafana `http://localhost:3000`, Prometheus `http://localhost:9090`.
Backend services are intentionally **not** published; everything goes through the gateway.

```bash
GW=http://localhost:8080
curl -s $GW/auth/register -H 'Content-Type: application/json' -d '{"email":"me@example.com","password":"password-123456"}'
TOKEN=$(curl -s $GW/auth/login -H 'Content-Type: application/json' -d '{"email":"me@example.com","password":"password-123456"}' \
        | sed -E 's/.*"accessToken":"([^"]+)".*/\1/')
curl -i $GW/users/me -H "Authorization: Bearer $TOKEN"
curl -i -X POST $GW/api/orders -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
     -d '{"description":"Widget","amountCents":1250,"currency":"EUR"}'
curl -i -X POST $GW/api/payments -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
     -H "Idempotency-Key: $(uuidgen)" -d '{"amountCents":5000,"currency":"EUR"}'
# watch the limiter: hammer the stricter payments API (default 10/s/user) and look for 429s
for i in $(seq 1 30); do curl -s -o /dev/null -w "%{http_code} " -X POST $GW/api/payments -H "Authorization: Bearer $TOKEN" \
     -H 'Content-Type: application/json' -H "Idempotency-Key: k-$i-$RANDOM$RANDOM" -d '{"amountCents":1,"currency":"EUR"}'; done; echo
```
Sample JWT claims (decode the middle segment): `{"iss":"rateguard-user-service","sub":"<user-uuid>","tenant":"default","plan":"BASIC","roles":["USER"],"exp":...,"jti":"..."}`.

Administration (as the bootstrap admin from `.env`): see [docs/API.md](docs/API.md) or import
[docs/postman/RateGuard.postman_collection.json](docs/postman/RateGuard.postman_collection.json). Example, matching the specification:
```bash
curl -s -X POST $GW/admin/rate-limits -H "Authorization: Bearer $ADMIN" -H 'Content-Type: application/json' \
  -d '{"plan":"PREMIUM","algorithm":"TOKEN_BUCKET","capacity":500,"refillRate":50,"timeUnit":"SECONDS","enabled":true}'
```
Gateways pick it up within seconds (Kafka notification, plus a 5-second version poll as a safety net): no restart.

### React console
Production: the `dashboard` compose service (port 8088; nginx proxies `/gw/` to the gateway). Development:
```bash
cd dashboard && npm install && npm run dev      # http://localhost:5173, proxies /gw to http://localhost:8080
```
Sign in with the admin account. Pages: traffic dashboard (totals, allowed vs rejected, 429 %, active users, tier / algorithm / API breakdowns,
Redis health per gateway, top rejected APIs, alerts) and policy administration (create, edit, enable/disable, delete).

## 8. Testing

```bash
mvn clean verify                 # all unit + integration tests; Docker must be running (Testcontainers: Redis, PostgreSQL, Kafka)
sh scripts/test-lua.sh           # the four Lua suites against a real Redis: no Java, no Docker needed (pip install redis)
```
| Area | Where |
|---|---|
| Five algorithms, per-user/global quotas, 1000 simultaneous requests | `api-gateway/.../ratelimit/*Test`, `common/src/test/lua/*.py` |
| Combined policies, multi-instance quota, gateway restart | `CombinedRateLimiterTest`, `MultiInstanceQuotaTest` |
| HTTP 429, headers, per-API strictness, global sharing, IP limits, queue smoothing | `RateLimitFilterIntegrationTest` |
| JWT (valid / invalid / expired / tampered), identity spoofing, routing | `GatewaySecurityRoutingTest`, `JwtServiceTest`, `UserServiceIntegrationTest` |
| PostgreSQL policy persistence, versioning, admin protection | `ConfigServiceIntegrationTest` |
| Kafka publish/consume; Kafka down | `KafkaEventSinkIntegrationTest`, `KafkaEventSinkOutageTest`, `TrafficEventConsumerTest` |
| Redis down / slow / saturated / recovery; fail-open vs fail-closed | `GuardedRateLimiterTest`, `RedisOutageIntegrationTest`, `RateLimitOutageIntegrationTest` |

## 9. Performance testing
k6 scenarios in [`perf/`](perf/README.md): 100 and 1000 concurrent users, a 10,000 req/s **target**, one abusive user, equal users, burst.
No throughput number is claimed anywhere in this repository; run the scripts and record results in the table in `perf/README.md`.

## 10. Monitoring
Micrometer metrics (all tag values bounded): `rateguard_requests_total{api,plan,algorithm,outcome}`, `rateguard_http_429_total{api}`,
`rateguard_limiter_duration_seconds`, `rateguard_redis_latency_seconds`, `rateguard_redis_failures_total{cause}`,
`rateguard_limiter_fallback_total{mode,cause}`, `rateguard_redis_circuit_state`, `rateguard_policy_version`, `rateguard_events_{sent,dropped,failed}_total`.
Grafana dashboard "RateGuard - Rate Limiting Overview" is provisioned automatically; Prometheus alert rules are in `deploy/prometheus/rules.yml`.
Every response carries `X-Correlation-Id`. OpenTelemetry tracing is wired in the gateway (off by default: set `TRACING_SAMPLING_PROBABILITY` and
`OTEL_EXPORTER_OTLP_TRACES_ENDPOINT`; no collector is included in the compose file).

## 11. Production deployment considerations
* **Redis availability:** use Sentinel or a managed Redis with a replica. Replication is asynchronous, so a failover can lose the last moments of counters
  (users briefly get fresh quota). Plan for it; do not treat limits as a billing ledger.
* **Redis Cluster:** per-subject keys are cluster-safe, but combined multi-policy checks across different subjects are not (CROSSSLOT). Stay on one primary
  (it handles far more than most gateways send) or redesign policies to a single hash tag.
* **Memory:** budget keys = active subjects x policies. Do not use `allkeys-lru` for limiter data: eviction silently resets quotas. Alert at ~70% memory.
* **Failure policy:** fail closed for payments and other safety-critical APIs, fail open for everything else, and alert on `RedisCircuitOpen`. See [docs/FAILURE_HANDLING.md](docs/FAILURE_HANDLING.md).
* **Trusted proxies:** set `RATEGUARD_TRUSTED_PROXIES` to your load balancer CIDRs, otherwise per-IP limits see only the balancer's address.
* **TLS and secrets:** terminate TLS at the edge; keep `.env` and the JWT key in a secret manager; rotate the internal token. The shipped compose file publishes infrastructure ports for development only.
* **Kafka:** replication factor 3 in production; events are best-effort and never block requests (dropped events are counted).
* **monitoring-service:** statistics are in-memory per instance. Run one instance, or move the rolling windows to a shared store before scaling it out.
* **JWT key rotation:** the JWKS endpoint publishes one key; rotation with overlap (two keys) is not implemented.
* **Clock:** limiter decisions use Redis time, so gateway clock drift does not matter; still run NTP for JWT expiry checks.

## 12. Verification status

| Item | Status |
|---|---|
| Lua scripts (token bucket, leaky bucket meter + queue, fixed window, sliding log, sliding counter, multi-policy) | **Executed on real Redis 7.0.15**: 67 checks pass (4 suites), including 1000-way concurrency, boundary burst, atomic multi-policy, multi-process "gateways" |
| React dashboard | **Built** with `npm run build` (Vite) |
| `common` module | **Compiled** with javac 21 and exercised |
| `StatsService`, `AbuseDetector` logic | **Executed** against Spring-annotation stubs (see `DEVELOPMENT_PROGRESS.md`) |
| YAML, JSON (Grafana, Postman), XML (POMs), shell and Node scripts | **Parsed / syntax-checked** |
| Spring Boot modules (gateway, user, config, order, payment, monitoring, service-security) | **Written, NOT compiled** (no Maven Central access where it was authored) |
| All JUnit / Testcontainers tests | **Written, NOT run** |
| Docker images, Compose stack, Kafka/Redis/Postgres wiring, Grafana/Prometheus runtime | **NOT started** |
| Pinned versions (Spring Boot 3.5.7, Spring Cloud 2025.0.0, Resilience4j 2.2.0, springdoc 2.8.9, Testcontainers 1.21.3) | **From memory: confirm on the first build** |
| Throughput / latency | **Not measured** (no claims made) |

Most likely first-run fixes: dependency versions, the Spring Cloud 2025.0 property names, how the gateway reports a refused connection (one test asserts the message), and timing-sensitive tests on slow machines.

## 13. Documents
[docs/API.md](docs/API.md) · [docs/ALGORITHM_COMPARISON.md](docs/ALGORITHM_COMPARISON.md) · [docs/FAILURE_HANDLING.md](docs/FAILURE_HANDLING.md) ·
[docs/INTERVIEW_QA.md](docs/INTERVIEW_QA.md) · [docs/TROUBLESHOOTING.md](docs/TROUBLESHOOTING.md) · [perf/README.md](perf/README.md) ·
[docs/postman/](docs/postman/) · [DEVELOPMENT_PROGRESS.md](DEVELOPMENT_PROGRESS.md)
