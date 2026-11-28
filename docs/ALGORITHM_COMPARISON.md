# Algorithm comparison

## Qualitative
| | Token bucket | Leaky bucket (meter) | Leaky bucket (queue) | Fixed window | Sliding window log | Sliding window counter |
|---|---|---|---|---|---|---|
| Accuracy | exact | exact | exact | exact per window, wrong across boundaries | exact | approximate (assumes even spread of the previous window) |
| Memory per key | 2 fields | 2 fields | 1 string | 2 fields | **O(limit)** entries | 3 fields |
| Burst handling | allows bursts up to capacity | tolerates bursts up to capacity | **smooths** bursts into a constant release rate | allows 2x at a boundary | allows exactly the limit in any window | removes the boundary spike; small over-admission possible |
| Output rate | bursty, bounded | bursty, bounded | constant | bursty | bursty | bursty |
| Redis work per check | 1 HMGET + 1 HSET + 1 PEXPIRE | same | 1 GET + 1 SET | 1 HMGET (+ HSET) | ZREMRANGEBYSCORE + ZCARD + ZADD (log n) | 1 HMGET + 1 HSET |
| Best for | per-user plan limits | when you reason in "drain rate" | protecting a slow downstream, evening out traffic | cheap coarse limits | small, sensitive limits (payments) | high-volume per-user limits |
| Weakness | needs two parameters | identical admission to token bucket | held requests cost gateway memory and latency; max hold = capacity / rate | boundary spike | memory grows with the limit | approximation error |

## Measured (real Redis 7.0.15, single node, Lua scripts; not a benchmark)
Boundary burst: limit 10 per 2 s window; 10 requests in the last ~250 ms of a window and 10 more just after the boundary:

| Fixed window | Sliding log | Sliding counter |
|---|---|---|
| **20 allowed** | 10 | 10 |

Accuracy trade-off of the counter: 10 requests at the end of a window, then 10 more half-way into the next window:

| | Extra admitted | True rolling count |
|---|---|---|
| Sliding log | 0 | 10 |
| Sliding counter | **5** | 15 (50% over the limit in this worst case) |

Concurrency (1000 simultaneous requests, one user, limit 100): fixed window **exactly 100**, sliding log **exactly 100** (100 distinct members),
sliding counter **exactly 100**, token bucket between 100 and 102 (capacity plus the tokens that refilled during the run), leaky bucket meter 100-102.
Five users x 200 simultaneous requests with limit 50: exactly 50 each.

Leaky bucket queue: five simultaneous requests received delays of 0, 100, 200, 300, 400 ms (release every 100 ms); the sixth was rejected; 30 queued
requests received release slots exactly 50 ms apart; with 1000 simultaneous requests and depth 50, every admitted request received its own slot.

Combined policies: 1000 simultaneous requests across 5 users with a per-user limit of 100 and a global limit of 150 allowed exactly 150, and
`sum(per-user counters) == global counter == allowed`: a request rejected by one policy consumed nothing from the others.
Four independent gateway processes x 250 requests against a limit of 100 allowed exactly 100.

## What was NOT measured
Per-algorithm Redis latency and throughput. Complexity statements above are from the scripts' operations, not from benchmarks.
Use `perf/` (k6) plus `redis-cli --latency` to measure on your hardware.

## Choosing
* Per-user, per-plan, bursty-friendly: **token bucket**.
* Small, critical limits where "never more than N in any window" matters (payments, login): **sliding window log**.
* Large limits with many users where memory matters: **sliding window counter**.
* Coarse global or abuse counters where a 2x edge case is acceptable: **fixed window**.
* Protecting a downstream that cannot take bursts: **leaky bucket queue** (accepting added latency).
