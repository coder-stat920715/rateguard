# RateGuard: Development Progress

Final status of the implementation. The original plan had 14 milestones with an approval pause after each; milestones 1 to 7 followed
that flow, and milestones 8 to 14 were then delivered in one pass at the request of the project owner.

## Milestones

| # | Milestone | State |
|---|---|---|
| 1 | Skeleton and infrastructure (parent POM, `common`, compose infra) | done |
| 2 | User service + RS256 JWT (JWKS, roles, plans) | done |
| 3 | Spring Cloud Gateway (JWT verification, routing, identity headers, correlation ids, JSON errors) | done |
| 4 | Fixed window + token bucket (Lua) | done |
| 5 | Sliding window log + counter (Lua) | done |
| 6 | Leaky bucket: meter and queue (Lua) | done |
| 7 | Redis resilience: atomic multi-policy script, circuit breaker, bulkhead, timeouts, fail-open / fail-closed | done |
| 8 | Global / user / API / IP / tenant / plan / service limits in the gateway filter, 429 + headers | done |
| 9 | Dynamic policy configuration (CRUD, versioning, safe cache invalidation) | done |
| 10 | Kafka (non-blocking publisher, consumers, abuse detection) | done |
| 11 | Prometheus metrics + Grafana dashboard + alert rules | done |
| 12 | React console (dashboard + policy admin) | done |
| 13 | Integration, concurrency and failure tests | written |
| 14 | Performance scripts (k6) + documentation | done |

## Verification log (what was actually executed)

| What | How | Result |
|---|---|---|
| Six Lua scripts | 4 Python suites against a real **Redis 7.0.15** (`sh scripts/test-lua.sh`) | **67 checks pass**: 18 (token bucket, fixed window) + 20 (sliding log/counter, boundary burst) + 17 (leaky bucket meter/queue) + 12 (atomic multi-policy, multi-process gateways) |
| `common` module | `javac --release 21`, classes run directly | compiles; key builder, rule validation, decision/event types behave as designed |
| `StatsService`, `AbuseDetector` | compiled against Spring-annotation stubs and run by a harness replaying the unit-test scenarios | 17 checks pass. **The run found a real bug**: an older event could overwrite a gateway's newer health report; fixed and covered by a regression test |
| Whole code base | all 167 Java files compiled together (`javac -implicit:none`) to cross-check internal references | found and fixed one real error (`MAX_POLICIES` not public, used across packages); everything else reported is a missing external dependency, as expected without Maven Central |
| React dashboard | `npm install && npm run build` (Vite) | builds |
| YAML (compose, Prometheus, rules, Grafana provisioning, all `application.yml`), JSON (Grafana dashboard, Postman), XML (all POMs), shell and Node scripts, k6 scripts | parsed / syntax-checked | valid |
| Compose | every `depends_on` target exists | valid |

## NOT verified (be aware)

* **No Spring Boot module was compiled and no JUnit / Testcontainers test was run**: the authoring sandbox could not reach Maven Central or Docker.
  The Java was cross-checked as described above, but expect some first-build fixes.
* **Docker images and the Compose stack were never started**; Kafka, PostgreSQL, Grafana and Prometheus wiring is unproven at runtime.
* **Versions pinned from memory**: Spring Boot 3.5.7, Spring Cloud 2025.0.0, Resilience4j 2.2.0, springdoc 2.8.9, Testcontainers 1.21.3, `confluentinc/cp-kafka:7.6.1`, `apache/kafka:3.9.0`.
* **Spring Cloud 2025.0 property names** (`spring.cloud.gateway.server.webflux.httpclient.*`) and the gateway starter artifact (`spring-cloud-starter-gateway-server-webflux`).
* **`GatewaySecurityRoutingTest.downstreamUnavailableGives503Json`** assumes how the gateway surfaces a refused connection.
* Timing-sensitive tests (window slide, boundary comparison, queue smoothing, outage recovery) use real clocks; widen tolerances on slow CI rather than loosening limits.
* A real Redis Sentinel failover and Redis Cluster behaviour were not exercised.
* **No throughput or latency figure has been measured**; none is claimed.

## First thing to run

```bash
mvn clean verify                                   # Docker must be running; fix any compile / version issue first
sh scripts/test-lua.sh                             # already green where it was authored
cp .env.example .env                               # edit every secret
sh deploy/scripts/gen-jwt-key.sh
docker compose --env-file .env -f deploy/docker-compose.yml up -d --build
```
Then follow the README (register, login, orders, payments, admin policies, console on :8088, Grafana on :3000) and `perf/README.md`.

## Design decisions worth remembering
* **Time from Redis**, never the gateway: no clock-skew disagreement between instances.
* **One atomic Lua call per request** covering all applicable policies (check all, then commit all): a request rejected by policy B never burns quota in policy A (measured against the naive sequential approach).
* **Fixed window and sliding counter keep the window inside one key**: cluster-safe single key, all gateways derive the same window.
* **Leaky bucket is two strategies**: the meter (admits what a token bucket admits) and the queue (virtual queue via "next free slot", gateway delays the request with a timer).
* **Failure policy per API** (payments fail closed with 503; others fail open), always flagged, counted, alerted; Lettuce `REJECT_COMMANDS` so outages do not become a command backlog.
* **Identity only from the verified JWT**; client identity headers stripped; registration cannot choose plan/role/tenant.
* **Policy distribution**: DB version bumped under a row lock, announced after commit on Kafka, per-instance consumer groups, plus a 5-second poll as safety net; whole-snapshot validation and monotonic versions.
* **Events are best-effort and aggregated** (one event per user and API per flush, not per request), bounded queue, dropped and counted when Kafka is down.
* **Schema per service** in the shared PostgreSQL so Flyway histories never collide.
* **Observability without cardinality risk**: tag values come from small fixed sets; users appear only as a 12-character hash.

## Known limitations
* Combined atomic checks need one Redis node (standalone/Sentinel); on Cluster, CROSSSLOT.
* Asynchronous replication can lose recent counters on failover.
* Sliding window counter is approximate (measured: up to 50% over in its worst case).
* The queueing leaky bucket is checked outside the atomic batch (can consume quota and then be rejected by the queue).
* monitoring-service windows are in memory (single instance).
* JWT key rotation with overlap is not implemented; access tokens cannot be revoked before they expire (15 minutes).
* Payments are a simulation (no money moves).
* At most 8 policies are enforced per request.
