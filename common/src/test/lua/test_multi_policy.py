"""Combined-policy atomicity + horizontal-scaling tests on a real Redis. Usage: python3 test_multi_policy.py [port]"""
import sys, time, pathlib, uuid, multiprocessing as mp
from concurrent.futures import ThreadPoolExecutor
import redis

PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 6399
LUA = pathlib.Path(__file__).resolve().parents[2] / "main" / "resources" / "lua"
SRC = {n: (LUA / f"{n}.lua").read_text() for n in ("multi_policy", "token_bucket", "fixed_window", "sliding_window_log")}
r = redis.Redis(port=PORT, decode_responses=True, max_connections=200)
MP = r.register_script(SRC["multi_policy"]); TB = r.register_script(SRC["token_bucket"])
FW = r.register_script(SRC["fixed_window"]); SWL = r.register_script(SRC["sliding_window_log"])
passed = failed = 0
H = 3_600_000

def check(name, cond, detail=""):
    global passed, failed
    if cond: passed += 1; print("PASS", name)
    else: failed += 1; print("FAIL", name, detail)

def k(): return "t:{" + uuid.uuid4().hex + "}"
def multi(policies):  # policies: [(key, algo, limit, param, permits)]
    keys = [p[0] for p in policies]
    args = [len(policies), uuid.uuid4().hex] + [x for p in policies for x in p[1:]]
    return MP(keys=keys, args=args)

# ---- 1. THE problem: naive sequential checks leak quota, the atomic script does not ----
user, glob = k(), k()
[FW(keys=[glob], args=[3, H, 1]) for _ in range(3)]                       # global quota already used up
naive_user = TB(keys=[user], args=[5, 0.001, 1])                           # naive: check user first ...
naive_glob = FW(keys=[glob], args=[3, H, 1])                               # ... then global rejects
leaked = 5 - float(r.hget(user, "tokens"))
check("Naive sequential check: user token is CONSUMED although global rejected (leak = %.0f token)" % leaked,
      naive_user[0] == 1 and naive_glob[0] == 0 and leaked >= 0.99)

user, glob = k(), k()
[FW(keys=[glob], args=[3, H, 1]) for _ in range(3)]
res = multi([(user, "tb", 5, 0.001, 1), (glob, "fw", 3, H, 1)])
check("Atomic multi-policy: rejected by global (policy index 1) ...", res[0] == 0 and res[1] == 1, res)
check("... and the user's bucket was NOT touched (no key created, nothing consumed)", r.exists(user) == 0)

# ---- 2. decisive policy selection ----
a, b = k(), k()
multi([(a, "fw", 1, H, 1), (b, "fw", 1, 2000, 1)])
res = multi([(a, "fw", 1, H, 1), (b, "fw", 1, 2000, 1)])
check("Rejected by two policies: reports the one with the LONGEST wait (1h window, index 0)", res[0] == 0 and res[1] == 0 and res[3] > 10_000, res)
a, b = k(), k()
res = multi([(a, "fw", 100, H, 1), (b, "fw", 10, H, 1)])
check("Allowed: reports the most restrictive policy (index 1, remaining 9)", res[0] == 1 and res[1] == 1 and res[2] == 9, res)

# ---- 3. all five algorithms in one call; state compatible with single-policy scripts ----
ks = [k() for _ in range(5)]
res = multi([(ks[0], "tb", 10, 1, 1), (ks[1], "lb", 10, 1, 1), (ks[2], "fw", 10, H, 1), (ks[3], "swl", 10, H, 1), (ks[4], "swc", 10, H, 1)])
check("All five algorithms combined in one atomic call are allowed", res[0] == 1, res)
single = TB(keys=[ks[0]], args=[10, 1, 1]); single_fw = FW(keys=[ks[2]], args=[10, H, 1]); single_swl = SWL(keys=[ks[3]], args=[10, H, 1, "x"])
check("Single-policy scripts continue on the state written by the combined script (tb 8 left, fw 8 left, swl 8 left)",
      single[1] == 8 and single_fw[1] == 8 and single_swl[1] == 8, (single, single_fw, single_swl))

# ---- 4. rejected sliding log stores nothing ----
s, g = k(), k()
multi([(s, "swl", 5, H, 1), (g, "fw", 1, H, 1)])
before = r.zcard(s)
res = multi([(s, "swl", 5, H, 1), (g, "fw", 1, H, 1)])
check("Sliding-log member is not added when another policy rejects (zcard stays %d)" % before, res[0] == 0 and r.zcard(s) == before == 1, res)

# ---- 5. error handling ----
try:
    multi([(k(), "nope", 1, 1, 1)]); check("Unknown algorithm raises an error", False)
except redis.ResponseError as e:
    check("Unknown algorithm raises a Redis error (%s)" % str(e)[:40], "unknown algorithm" in str(e))

# ---- 6. concurrency invariant: global limit 150, per-user limit 100, 5 users x 200 simultaneous requests ----
glob = k(); users = [k() for _ in range(5)]
def one(i):
    u = i % 5
    return u, multi([(users[u], "fw", 100, H, 1), (glob, "fw", 150, H, 1)])[0]
with ThreadPoolExecutor(100) as ex: out = list(ex.map(one, range(1000)))
allowed = sum(a for _, a in out)
per = [sum(a for u, a in out if u == i) for i in range(5)]
user_counts = [int(r.hget(u, "count") or 0) for u in users]; glob_count = int(r.hget(glob, "count"))
check("Concurrent combined limits: exactly 150 allowed in total (global cap), none above 100 per user (per=%s)" % per,
      allowed == 150 and max(per) <= 100, (allowed, per))
check("Invariant: sum of per-user counters == global counter == allowed (no quota consumed by a rejected request)",
      sum(user_counts) == glob_count == allowed and user_counts == per, (user_counts, glob_count, allowed))

# ---- 7. horizontal scaling: N independent 'gateway' processes must not multiply the quota ----
def gateway_instance(args):
    key, n = args
    cli = redis.Redis(port=PORT, decode_responses=True)                       # own connection pool = own gateway
    script = cli.register_script(SRC["multi_policy"])
    return sum(script(keys=[key], args=[1, uuid.uuid4().hex, "fw", 100, H, 1])[0] for _ in range(n))
key = k()
with mp.Pool(4) as pool: counts = pool.map(gateway_instance, [(key, 250)] * 4)
check("4 independent gateway processes x 250 requests, limit 100 -> exactly 100 allowed in total (per process %s)" % counts,
      sum(counts) == 100, counts)

print("\n%d passed, %d failed" % (passed, failed)); sys.exit(1 if failed else 0)
