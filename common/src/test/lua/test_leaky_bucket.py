"""Leaky bucket meter + queue (shaper) against a real Redis. Usage: python3 test_leaky_bucket.py [port]"""
import sys, time, math, pathlib, uuid
from concurrent.futures import ThreadPoolExecutor
import redis

PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 6399
LUA = pathlib.Path(__file__).resolve().parents[2] / "main" / "resources" / "lua"
r = redis.Redis(port=PORT, decode_responses=True, max_connections=200)
LB = r.register_script((LUA / "leaky_bucket.lua").read_text())
LQ = r.register_script((LUA / "leaky_bucket_queue.lua").read_text())
passed = failed = 0

def check(name, cond, detail=""):
    global passed, failed
    if cond: passed += 1; print("PASS", name)
    else: failed += 1; print("FAIL", name, detail)

def k(): return "t:{" + uuid.uuid4().hex + "}"
def lb(key, cap, rate, p=1): return LB(keys=[key], args=[cap, rate, p])
def lq(key, cap, rate, p=1): return LQ(keys=[key], args=[cap, rate, p])

# ======================= meter =======================
key = k(); res = [lb(key, 10, 5) for _ in range(10)]
check("Meter: 10 requests fill an empty bucket of 10", all(x[0] == 1 for x in res) and res[-1][1] == 0, res[-1])
over = lb(key, 10, 5)
check("Meter: 11th rejected; retry ~ one drop at 5/s = ~200ms", over[0] == 0 and 1 <= over[2] <= 200, over)

key = k(); [lb(key, 10, 5) for _ in range(10)]; time.sleep(1.0)
got = sum(lb(key, 10, 5)[0] for _ in range(10))
check("Meter: ~5 drops leak out in 1s at 5/s -> ~5 more admitted", 4 <= got <= 6, got)

key = k(); [lb(key, 10, 5) for _ in range(10)]; time.sleep(2.3)
check("Meter: fully drained after 2s+ -> whole capacity available again", sum(lb(key, 10, 5)[0] for _ in range(10)) == 10)

a, b = k(), k(); [lb(a, 3, 1) for _ in range(3)]
check("Meter isolation: A full, B untouched", lb(a, 3, 1)[0] == 0 and lb(b, 3, 1)[0] == 1)

key = k(); x = lb(key, 5, 1, 3); y = lb(key, 5, 1, 3); z = lb(key, 5, 1, 2)
check("Meter multi-permit: 3 ok, 3 rejected (adds nothing), 2 ok", (x[0], y[0], z[0]) == (1, 0, 1), (x, y, z))

key = k(); lb(key, 10, 5); ttl = r.pttl(key)
check("Meter TTL ~ time-to-empty + 1s (1000..1300ms for level 1 at 5/s)", 900 < ttl <= 1300, ttl)

key = k(); t0 = time.time()
with ThreadPoolExecutor(100) as ex: out = list(ex.map(lambda _: lb(key, 100, 1)[0], range(1000)))
dur = time.time() - t0; allowed = sum(out); level = float(r.hget(key, "level"))
check("Meter concurrency: 1000 simultaneous -> allowed within [100, %d]; stored level <= capacity (level=%.2f)" % (100 + math.ceil(dur) + 1, level),
      100 <= allowed <= 100 + math.ceil(dur) + 1 and level <= 100.0001, (allowed, level))

# ======================= queue / shaper =======================
key = k(); res = [lq(key, 5, 10) for _ in range(5)]            # interval = 100ms
delays = [x[4] for x in res]
check("Queue: 5 simultaneous requests are spread out ~100ms apart (delays %s)" % delays,
      all(x[0] == 1 for x in res) and delays[0] <= 2 and all(abs(delays[i] - 100 * i) <= 8 for i in range(5)), delays)
full = lq(key, 5, 10)
check("Queue: 6th request rejected because the queue is full (retry <= 100ms)", full[0] == 0 and 1 <= full[2] <= 100, full)

key = k(); res = [lq(key, 50, 20) for _ in range(30)]           # interval = 50ms
slots = [x[5] for x in res]; gaps = [slots[i + 1] - slots[i] for i in range(len(slots) - 1)]
check("Queue smoothing: release slots are exactly 50ms apart (min gap %d, max gap %d)" % (min(gaps), max(gaps)),
      all(49 <= g <= 51 for g in gaps), gaps)

key = k(); [lq(key, 5, 10) for _ in range(5)]; time.sleep(0.6)
nxt = lq(key, 5, 10)
check("Queue drains: after the queue empties the next request has ~0 delay", nxt[0] == 1 and nxt[4] <= 2, nxt)

key = k(); lq(key, 5, 10, 3); big = lq(key, 5, 10, 3); ok = lq(key, 5, 10, 2)
check("Queue multi-permit: 3 queued, 3 rejected (queue unchanged), 2 fit", (big[0], ok[0]) == (0, 1), (big, ok))

key = k(); lq(key, 5, 10); ttl = r.pttl(key)
check("Queue TTL = time until queue empty + 1s", 900 < ttl <= 1200, ttl)

key = k(); t0 = time.time()
with ThreadPoolExecutor(100) as ex: out = list(ex.map(lambda _: lq(key, 50, 1), range(1000)))   # interval 1000ms, depth 50
dur = time.time() - t0; adm = [x for x in out if x[0] == 1]; slots = sorted(x[5] for x in adm)
gaps = [slots[i + 1] - slots[i] for i in range(len(slots) - 1)]
check("Queue concurrency: 1000 simultaneous, depth 50 -> admitted within [50, %d] (took %.2fs)" % (50 + math.ceil(dur) + 1, dur),
      50 <= len(adm) <= 50 + math.ceil(dur) + 1, len(adm))
check("Queue concurrency: every admitted request got its OWN slot, >= 999ms apart (no two released together)",
      all(g >= 999 for g in gaps), min(gaps) if gaps else None)

a, b = k(), k(); [lq(a, 2, 1) for _ in range(2)]
check("Queue isolation: A full, B untouched (delay 0)", lq(a, 2, 1)[0] == 0 and lq(b, 2, 1)[0] == 1)

print("\n%d passed, %d failed" % (passed, failed)); sys.exit(1 if failed else 0)
