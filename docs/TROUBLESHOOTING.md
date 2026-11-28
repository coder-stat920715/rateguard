# Production troubleshooting guide

| Symptom | Likely cause | Check | Fix |
|---|---|---|---|
| Users get **429** unexpectedly | Policy too strict, or overlapping policies | `GET /admin/rate-limits`; the 429's `RateLimit-Limit` shows which policy decided; Grafana "429 by API" | Edit/disable the policy (no restart). Two policies on the same key keep the stricter |
| Everyone gets **503** "Rate limiter unavailable" on payments | Redis down/slow and payments **fail closed** (by design) | `rateguard_redis_circuit_state`, `rateguard_redis_failures_total{cause}`, health `rateLimiter` | Restore Redis. Decide whether the API should fail open (`rateguard.ratelimit.failure-modes`) |
| Header `X-RateLimit-Status: degraded` | Redis unreachable; failure policy decided | Alert `RedisCircuitOpen` / `RateLimiterDegraded` | Fix Redis; the circuit closes by itself ~5 s after Redis answers |
| `rateguard_redis_failures_total{cause="timeout"}` rising | Redis slow (big keys, CPU, network, `KEYS`/slow commands) | `redis-cli --latency`, `SLOWLOG GET`, `INFO commandstats` | Find the slow command; scale Redis; the sliding log with huge limits is a usual suspect |
| `cause="bulkhead_full"` | More concurrent limiter calls than `max-concurrent-redis-calls` | Redis latency; gateway CPU | Fix Redis latency first; raise the limit only if Redis is healthy |
| `cause="script_error"` / log mentions CROSSSLOT | Running Redis Cluster with combined policies | `redis-cli cluster info` | Use standalone/Sentinel, or co-locate keys |
| Policy change not taking effect | Config service or Kafka unreachable; stale gateway | `rateguard_policy_version` per gateway vs `GET /internal/policies`; `rateguard_policy_load_total{outcome}` | Check `RATEGUARD_INTERNAL_TOKEN` matches on both services; the 5 s poll heals lost Kafka messages |
| `outcome="invalid"` policy loads | A stored policy fails validation | Gateway WARN log; the whole snapshot is rejected, last good stays | Fix or delete the offending policy |
| Gateway keeps old policies after the config DB was reset | Version went backwards | Compare versions | Restart gateways (versions only move forward by design) |
| All per-IP limits hit one address | Gateway sees the load balancer's IP | request logs | Set `RATEGUARD_TRUSTED_PROXIES` to the balancer CIDRs |
| Quotas reset after a Redis restart | No persistence / failover with async replication | `INFO persistence`, `INFO replication` | Enable AOF; accept brief quota loss on failover |
| 401 "Invalid or expired token" everywhere | Gateway cannot fetch the JWKS (user-service down) or issuer mismatch; expired tokens (15 min) | gateway logs; `curl user-service:8081/.well-known/jwks.json` inside the network | Restore user-service; check `RATEGUARD_JWT_ISSUER` |
| Dashboard shows no data | monitoring-service not receiving events (Kafka) or restarted (in-memory window) | `rateguard_events_{sent,dropped,failed}_total`; monitoring logs | Fix Kafka; data refills within a minute |
| Dashboard says "UNKNOWN" Redis health | No gateway summary events yet (5 s flush) or Kafka down | Kafka health | Wait / fix Kafka |
| `rateguard_events_dropped_total` > 0 | Kafka slow or down | broker health | Events are best-effort; requests are unaffected |
| Memory growth in Redis | More active subjects x policies than planned; wrong eviction policy | `INFO memory`, `DBSIZE`, `MEMORY USAGE <key>` | Size Redis; avoid `allkeys-lru` (it resets quotas) |
| Slow startup, services restart-loop | Dependencies not ready | `docker compose ps`, service logs | `start_period` is 45 s; check Postgres/Kafka health first |

## Useful commands
```bash
docker compose -f deploy/docker-compose.yml ps
docker compose -f deploy/docker-compose.yml logs -f api-gateway
redis-cli -a "$REDIS_PASSWORD" --scan --pattern 'rg:*' | head          # inspect limiter keys
redis-cli -a "$REDIS_PASSWORD" TTL 'rg:{default:user:<id>}:orders:tb'
redis-cli -a "$REDIS_PASSWORD" HGETALL 'rg:{default:user:<id>}:orders:tb'
curl -s localhost:8080/actuator/health/readiness
```
Follow one request end to end with its `X-Correlation-Id` response header (present on every response, including 401/403/429).
