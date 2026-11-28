# Performance testing

Tool: [k6](https://k6.io). **Nothing here claims a result.** The scripts define scenarios and thresholds; the numbers
come from running them on your hardware. Do not quote a throughput figure unless a run produced it.

## 1. Prepare
```bash
docker compose --env-file .env -f deploy/docker-compose.yml up -d --build
export ADMIN_EMAIL=... ADMIN_PASSWORD=...        # the bootstrap admin from .env
./perf/prepare.sh                                # lifts the auth-IP and global limits for the test
node perf/seed-tokens.mjs 1000                   # 1000 users -> perf/k6/tokens.json (tokens valid 15 minutes: seed right before)
```

## 2. Scenarios (`perf/k6/`)
| Script | What it exercises |
|---|---|
| `scenario-100-users.js` | 100 concurrent users, own tokens, inside their quota |
| `scenario-1000-users.js` | ramp to 1000 concurrent users |
| `scenario-10k-rps.js` | constant 10,000 req/s arrival rate (a **target**; compare k6's achieved rate and `dropped_iterations`) |
| `scenario-abusive-user.js` | one user floods at 800 rps, 20 normal users stay unaffected (per-user isolation) |
| `scenario-equal-users.js` | 50 users with identical steady load: rejection rate should be equal |
| `scenario-burst.js` | 50 rps -> 3000 rps spike for 10 s -> 50 rps (burst tolerance and recovery) |

```bash
cd perf/k6
k6 run scenario-100-users.js
k6 run --summary-export=out-1000.json scenario-1000-users.js
k6 run --out experimental-prometheus-rw scenario-burst.js   # optional: stream into Prometheus/Grafana
```

## 3. What to record
| Measure | Where to read it |
|---|---|
| Throughput | k6 `http_reqs` rate, `iterations` rate, `dropped_iterations` |
| P50 / P95 / P99 latency | k6 `http_req_duration` (use `served_latency` for 200s only) |
| Rejection rate | k6 `rate_limited`; Grafana "Rejected (429) %" |
| Limiter latency | Grafana "Rate-limiter latency p50/p95/p99" (`rateguard_limiter_duration_seconds`) |
| Redis latency | Grafana "Redis call latency"; `redis-cli -a $REDIS_PASSWORD --latency` and `--latency-history`; `redis-cli info commandstats` |
| CPU / memory | `docker stats`; Grafana "Gateway CPU" and "Gateway heap used" |

Load generator and system under test compete for CPU when run on one machine. For meaningful numbers run k6 on a separate host,
pin container CPU limits, and note the hardware next to every result.

## 4. Clean up
```bash
./perf/restore.sh      # puts the default 20/min auth-IP and 10,000/s global policies back
```

## 5. Results log (fill in from real runs)
| Date | Hardware | Scenario | Throughput | p50 | p95 | p99 | 429 % | Notes |
|---|---|---|---|---|---|---|---|---|
| | | | | | | | | |
