"""Runs the real Lua scripts against a real Redis (default localhost:6399). Usage: python3 test_lua_scripts.py [port]"""
import sys, time, math, pathlib, uuid
from concurrent.futures import ThreadPoolExecutor
import redis

PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 6399
LUA = pathlib.Path(__file__).resolve().parents[2] / "main" / "resources" / "lua"
r = redis.Redis(port=PORT, decode_responses=True, max_connections=200)
TB = r.register_script((LUA / "token_bucket.lua").read_text())
FW = r.register_script((LUA / "fixed_window.lua").read_text())
passed = failed = 0

def check(name, cond, detail=""):
    global passed, failed
    if cond: passed += 1; print("PASS", name)
    else: failed += 1; print("FAIL", name, detail)

def k(): return "t:{" + uuid.uuid4().hex + "}"
def tb(key, cap, rate, permits=1): return TB(keys=[key], args=[cap, rate, permits])
def fw(key, limit, win_ms, permits=1): return FW(keys=[key], args=[limit, win_ms, permits])

# ---------------- token bucket ----------------
key = k(); res = [tb(key, 100, 10)[0] for _ in range(100)]
check("TB burst: 100 requests allowed instantly from a full bucket", sum(res) == 100, sum(res))
over = tb(key, 100, 10)
check("TB 101st request rejected", over[0] == 0, over)
check("TB rejected: retry_after_ms between 1 and 100", 1 <= over[2] <= 100, over)

key = k(); [tb(key, 100, 10) for _ in range(100)]
time.sleep(0.5)
refilled = sum(tb(key, 100, 10)[0] for _ in range(10))
check("TB refill: ~5 tokens back after 0.5s at 10/s", 4 <= refilled <= 6, refilled)

a, b = k(), k(); [tb(a, 5, 1) for _ in range(5)]
check("TB isolation: exhausting user A leaves user B untouched", tb(a, 5, 1)[0] == 0 and tb(b, 5, 1)[0] == 1)

key = k(); tb(key, 100, 10); ttl = r.pttl(key)
check("TB TTL set to about time-to-full + 1s (11000ms)", 9000 < ttl <= 11000, ttl)

key = k(); tb(key, 10, 1); r.hset(key, "ts", int(time.time() * 1000) - 10**9)  # idle for ~11 days
check("TB tokens never exceed capacity after long idle", sum(tb(key, 10, 1)[0] for _ in range(30)) <= 11)

key = k(); res = [tb(key, 2, 0.5)[0] for _ in range(3)]
check("TB fractional rate 0.5/s: 2 allowed then rejected", res == [1, 1, 0], res)

key = k(); r1 = tb(key, 100, 10, 30)
check("TB multi-permit: consumes 30, remaining 70", r1[0] == 1 and r1[1] == 70, r1)

key = k(); t0 = time.time()
with ThreadPoolExecutor(100) as ex: out = list(ex.map(lambda _: tb(key, 100, 1)[0], range(1000)))
dur = time.time() - t0; allowed = sum(out); max_ok = 100 + math.ceil(dur * 1) + 1
check("TB concurrency: 1000 simultaneous requests, one user -> allowed within [100, %d] (took %.2fs)" % (max_ok, dur),
      100 <= allowed <= max_ok, allowed)

# ---------------- fixed window ----------------
key = k(); WIN = 3_600_000
start0 = None; res = []
for i in range(100):
    x = fw(key, 100, WIN); res.append(x)
check("FW: 100 allowed in window, remaining counts down to 0", all(x[0] == 1 for x in res) and res[-1][1] == 0, res[-1])
rej = fw(key, 100, WIN)
check("FW: 101st rejected with retry_after_ms == ms_until_reset > 0", rej[0] == 0 and rej[2] == rej[3] and rej[2] > 0, rej)
ttl = r.pttl(key)
check("FW TTL <= window", 0 < ttl <= WIN, ttl)

key = k(); fw(key, 5, WIN, 3); second = fw(key, 5, WIN, 3); third = fw(key, 5, WIN, 2)
check("FW rejected request consumes nothing (3 ok, 3 rejected, then 2 ok)", (second[0], third[0]) == (0, 1), (second, third))

a, b = k(), k(); [fw(a, 3, WIN) for _ in range(3)]
check("FW isolation: user A exhausted, user B fine", fw(a, 3, WIN)[0] == 0 and fw(b, 3, WIN)[0] == 1)

key = k(); [fw(key, 2, 1000) for _ in range(2)]; blocked = fw(key, 2, 1000)
time.sleep(blocked[3] / 1000 + 0.05)
check("FW: counter resets at the window boundary", blocked[0] == 0 and fw(key, 2, 1000)[0] == 1, blocked)

key = k()
now_ms = int(r.time()[0] * 1000)
while (now_ms % WIN) > WIN - 5000: time.sleep(1); now_ms = int(r.time()[0] * 1000)   # avoid straddling a window edge
with ThreadPoolExecutor(100) as ex: out = list(ex.map(lambda _: fw(key, 100, WIN)[0], range(1000)))
check("FW concurrency: 1000 simultaneous requests, one user -> EXACTLY 100 allowed", sum(out) == 100, sum(out))

users = [k() for _ in range(5)]
with ThreadPoolExecutor(100) as ex: out = list(ex.map(lambda i: (i % 5, fw(users[i % 5], 50, WIN)[0]), range(1000)))
per = [sum(a for u, a in out if u == i) for i in range(5)]
check("FW multi-user concurrency: 5 users x 200 requests -> each gets exactly 50", per == [50] * 5, per)

print("\n%d passed, %d failed" % (passed, failed)); sys.exit(1 if failed else 0)
