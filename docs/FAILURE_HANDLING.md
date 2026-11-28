# Failure handling

## Principle
The limiter protects the platform; it must not become its single point of failure, and it must never fail **silently**.
When Redis cannot answer, a per-API policy decides, the answer is flagged, counted, logged and alerted.

## Fail open vs fail closed
| | Fail open | Fail closed |
|---|---|---|
| Behaviour | request is allowed | request is refused with **503** + `Retry-After` |
| Protects | availability | the protected resource |
| Risk | no limit while Redis is down: abuse and overload possible | outage of the API while Redis is down |
| Use for | orders, reads, most APIs | **payments**, money movement, anything where an unlimited burst is more damaging than downtime |

Defaults (`application.yml`): `default-failure-mode: FAIL_OPEN`, `failure-modes: {payments: FAIL_CLOSED}`. For financial APIs the cost of a few seconds
of "service unavailable, retry" is far lower than the cost of an unthrottled flood against a payment processor or a fraud/guessing attack, and
payments are idempotent (`Idempotency-Key`), so clients can retry safely. Degraded answers carry `X-RateLimit-Status: degraded`.

## Protection layers around every Redis call (`GuardedRateLimiter`)
1. **Timeout** 150 ms (shorter than the Redis client's own 200 ms), so the gateway decides before the client gives up.
2. **Bulkhead** (256 concurrent calls, no waiting): the "connection pool exhausted" guard for a multiplexed Lettuce connection. Excess calls fail fast.
3. **Circuit breaker** (Resilience4j; opens at 50% failures over a 20-call window, min 10 calls; half-open probes after 5 s). While open, requests are decided instantly by
   the failure policy and Redis is left alone to recover. It closes by itself.
4. **Lettuce `REJECT_COMMANDS`**: by default Lettuce *queues* commands while disconnected (a growing backlog); here they fail immediately.
5. Invalid policy/request (`IllegalArgumentException`) is surfaced, never hidden behind fail-open, and does not trip the breaker.

Observability: `rateguard_redis_failures_total{cause}`, `rateguard_limiter_fallback_total{mode,cause}`, `rateguard_redis_circuit_state`,
health detail `rateLimiter.redisCircuit`, Prometheus alerts `RedisCircuitOpen` and `RateLimiterDegraded`, and a throttled WARN log (once per 10 s).

## The ten scenarios
| # | Scenario | Behaviour | Test |
|---|---|---|---|
| 1 | Redis unavailable | fallback per API, circuit opens, auto-recovery | `GuardedRateLimiterTest`, `RateLimitOutageIntegrationTest` (container frozen / thawed) |
| 2 | Redis timeout | 150 ms timeout -> fallback, counted as `timeout` | `GuardedRateLimiterTest.slowRedis...`, outage tests |
| 3 | Connection pool / capacity exhausted | bulkhead rejects fast -> fallback, cause `bulkhead_full` | `GuardedRateLimiterTest.saturatedGateway...` |
| 4 | Kafka unavailable | events dropped and counted; requests never wait | `KafkaEventSinkOutageTest` (1000 publishes < 500 ms with Kafka down) |
| 5 | Sudden traffic spike | token bucket absorbs the burst, then rejects; Redis work is one call per request | `RateLimitFilterIntegrationTest` (1000 concurrent), `perf/k6/scenario-burst.js` |
| 6 | Gateway instance failure | state lives in Redis; the other instances and a restarted instance continue the same quotas | `MultiInstanceQuotaTest` |
| 7 | Concurrent requests, same user | single atomic script: exactly the quota is admitted | Lua suites, `*RateLimiterTest`, `RateLimitFilterIntegrationTest` |
| 8 | Redis failover | connections fail -> breaker/policy; after promotion the gateway reconnects. **Replication is asynchronous: recent counters may be lost** (brief extra quota) | pause/thaw tests approximate it; a real Sentinel failover is not tested |
| 9 | Invalid rate-limit configuration | admin API returns 400; a bad snapshot is rejected as a whole and the last good one keeps being enforced | `PolicyCacheTest`, `ConfigServiceIntegrationTest`, `RateLimitRule` validation |
| 10 | Downstream microservice unavailable | gateway answers 503 JSON (504 on timeout); the rate limit is still applied | `GatewaySecurityRoutingTest` |

## Policy distribution failures
* Config service down: gateways keep enforcing the last good snapshot (or the built-in defaults); `rateguard_policy_load_total{outcome="error"}` and an alert.
* Kafka message lost: the 5-second version poll heals it.
* Versions only move forward: a delayed or duplicated message cannot roll policies back. If the config database is reset to a lower version, restart the gateways.
