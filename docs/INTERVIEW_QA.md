# Interview questions and answers

**1. Why is a global rate limit not enough?**
It protects the platform in total but not fairness: one abusive user can consume the whole budget and starve everyone else. Per-user limits contain the
blast radius; per-API limits protect sensitive endpoints; per-IP limits cover anonymous endpoints. A request must pass all of them.

**2. Why do you need Redis when the gateway is horizontally scaled?**
An in-memory counter per instance multiplies the effective quota by the number of instances and resets on restart. Redis is the single source of truth
shared by all instances. Tested: 4 gateway instances sharing one limit admitted exactly the limit, and a "restarted" instance did not hand out a fresh quota.

**3. How do Lua scripts prevent race conditions?**
A naive get-then-set lets two requests read the same value and both pass. Redis runs a Lua script atomically (nothing interleaves), so check-and-update is one indivisible
step. Measured: 1000 simultaneous requests for a limit of 100 admitted exactly 100.

**4. Why does time come from Redis `TIME` and not the gateway?**
Gateways' clocks differ. With client time two gateways could disagree about the current window or token refill. Redis time is one clock for everyone.

**5. Explain token bucket vs leaky bucket.**
Token bucket allows bursts up to capacity then a sustained refill rate. Leaky bucket as a meter admits the same traffic (mirror image). Leaky bucket as a queue is the
different one: it releases requests at a constant rate, smoothing bursts at the cost of added latency. Here the queue is virtual: Redis stores only "next free slot" and the gateway delays the request.

**6. What is the problem with fixed windows?**
At a boundary a client can send the limit at the end of one window and again at the start of the next: up to 2x in a short span (measured: 20 instead of 10).

**7. Sliding window log vs counter?**
The log stores every accepted request: exact, memory grows with the limit. The counter weights the previous window: O(1) memory, approximate. Measured: the counter admitted 5 extra after an end-of-window burst.

**8. How do you apply several policies at once without leaking quota?**
Check all first (read-only), commit all only if all pass, in one Lua script. Sequentially, a request rejected by the global limit would already have consumed the user's token (measured: it did).
Trade-off: needs keys on one Redis node; on Redis Cluster that is a CROSSSLOT error.

**9. Fail open or fail closed when Redis is down?**
Per API. Fail open for ordinary APIs (availability); fail closed for payments (an unthrottled burst is worse than a short outage, and payments are idempotent so retries are safe). Never silent: flagged, counted, alerted.

**10. How do you stop a dead Redis from taking the gateway down with it?**
Timeout, bulkhead and circuit breaker around every call, plus Lettuce rejecting commands while disconnected instead of queueing them. When the circuit is open, decisions are instant and Redis is left to recover.

**11. How is the user identity secured?**
JWT RS256 verified at the gateway with the user-service's public key. The gateway strips client-sent identity headers and sets them from the token. Plan and role cannot be chosen at registration.

**12. How are policies changed without a restart, and safely?**
Admin API writes to PostgreSQL and bumps a global version under a row lock in the same transaction. After commit it announces on Kafka; every gateway (own consumer group) refreshes, and also polls the version every 5 s. A snapshot is validated as a whole before an atomic swap; versions only move forward.

**13. Why does each gateway use its own Kafka consumer group?**
With a shared group a message goes to only one instance and the others stay stale. Every instance must see every change.

**14. How do you avoid Kafka latency on the request path?**
Requests only count in memory. A scheduler flushes a few aggregated events every 5 s into a bounded queue drained by one background thread. If Kafka is down the queue fills, events are dropped and counted; requests are never affected.

**15. How do you keep metrics from exploding in cardinality?**
Only bounded tag values: a fixed set of API names, three plans (plus anonymous/unknown), the algorithm enum, four outcomes. Never user ids, IPs or paths.

**16. How is the per-IP limit made trustworthy?**
`X-Forwarded-For` is attacker-controlled. It is used only when the direct peer is a configured trusted proxy, taking the right-most non-trusted hop; malformed values fall back to the peer address.

**17. What happens on a Redis failover?**
Connections fail, the breaker opens, the failure policy applies; after promotion the client reconnects and the breaker closes. Replication is asynchronous so recent counters can be lost: limits are best-effort protection, not an accounting ledger.

**18. Why are the payment endpoints idempotent?**
A 429, timeout or fail-closed 503 makes clients retry. The `Idempotency-Key` makes a retry return the original result instead of charging twice.

**19. What are the weak points of this design?**
Combined atomic checks need one Redis node; async replication can lose counters; the sliding counter is approximate; monitoring statistics are in memory; the queue leaky bucket holds requests; JWT key rotation with overlap is not implemented; and, honestly, the Java modules have not been compiled or run by the author's tooling yet.

**20. How would you scale it further?**
Gateways are stateless: add instances. Redis: one primary handles very high rates (each check is one call); use a managed Redis; shard by tenant if one node is not enough (accepting that cross-tenant combined checks are no longer atomic). Move monitoring windows to a shared store and add partitions for the traffic topic.
