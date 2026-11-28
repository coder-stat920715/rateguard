"""Sliding window log + counter against a real Redis, plus a measured boundary-burst comparison with fixed window.
Usage: python3 test_sliding_scripts.py [port]"""
import sys, time, math, pathlib, uuid
from concurrent.futures import ThreadPoolExecutor
import redis

PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 6399
LUA = pathlib.Path(__file__).resolve().parents[2] / "main" / "resources" / "lua"
r = redis.Redis(port=PORT, decode_responses=True, max_connections=200)
FW = r.register_script((LUA / "fixed_window.lua").read_text())
SWL = r.register_script((LUA / "sliding_window_log.lua").read_text())
SWC = r.register_script((LUA / "sliding_window_counter.lua").read_text())
passed = failed = 0

def check(name, cond, detail=""):
    global passed, failed
    if cond: passed += 1; print("PASS", name)
    else: failed += 1; print("FAIL", name, detail)

def k(): return "t:{" + uuid.uuid4().hex + "}"
def fw(key, limit, w, p=1): return FW(keys=[key], args=[limit, w, p])
def swl(key, limit, w, p=1): return SWL(keys=[key], args=[limit, w, p, uuid.uuid4().hex])
def swc(key, limit, w, p=1): return SWC(keys=[key], args=[limit, w, p])
def now_ms(): s, us = r.time(); return int(s) * 1000 + int(us) // 1000
def wait_phase(w, lo, hi):  # block until now % w is in [lo, hi]
    while not (lo <= now_ms() % w <= hi): time.sleep(0.005)

H = 3_600_000  # 1h window: no boundary inside a test run (we also avoid the last seconds of the hour)
def avoid_hour_edge():
    while now_ms() % H > H - 8000: time.sleep(1)

# =============== sliding window log ===============
avoid_hour_edge()
key = k(); res = [swl(key, 100, H) for _ in range(100)]
check("SWL: 100 allowed, remaining counts down to 0", all(x[0] == 1 for x in res) and res[-1][1] == 0, res[-1])
rej = swl(key, 100, H)
check("SWL: 101st rejected, retry in (0, window]", rej[0] == 0 and 0 < rej[2] <= H, rej)

key = k(); [swl(key, 4, 1000) for _ in range(2)]; time.sleep(0.5); [swl(key, 4, 1000) for _ in range(2)]
full = swl(key, 4, 1000)
time.sleep(0.6)   # ~1.1s after the first two: they have slid out, the later two have not
after = [swl(key, 4, 1000)[0] for _ in range(3)]
check("SWL slides: full at 0.5s, then after the first 2 expire exactly 2 slots free (2 ok, 3rd rejected)",
      full[0] == 0 and after == [1, 1, 0], (full, after))

key = k(); swl(key, 1, 1000); second = swl(key, 1, 1000)
time.sleep(second[2] / 1000 + 0.02)
check("SWL: retry_after_ms is accurate (allowed right after waiting it)", second[0] == 0 and swl(key, 1, 1000)[0] == 1, second)

key = k(); a = swl(key, 5, H, 3); b = swl(key, 5, H, 3); c = swl(key, 5, H, 2)
check("SWL multi-permit: 3 ok, 3 rejected (nothing stored), 2 ok", (a[0], b[0], c[0]) == (1, 0, 1) and r.zcard(key) == 5, (a, b, c))

key = k(); [swl(key, 100, H) for _ in range(1000)]
check("SWL memory bounded by limit: 1000 requests -> 100 entries; TTL <= window", r.zcard(key) == 100 and 0 < r.pttl(key) <= H)

avoid_hour_edge()
key = k()
with ThreadPoolExecutor(100) as ex: out = list(ex.map(lambda _: swl(key, 100, H)[0], range(1000)))
check("SWL concurrency: 1000 simultaneous requests, one user -> EXACTLY 100 allowed, 100 distinct members",
      sum(out) == 100 and r.zcard(key) == 100, (sum(out), r.zcard(key)))

users = [k() for _ in range(5)]
with ThreadPoolExecutor(100) as ex: out = list(ex.map(lambda i: (i % 5, swl(users[i % 5], 50, H)[0]), range(1000)))
per = [sum(a for u, a in out if u == i) for i in range(5)]
check("SWL multi-user concurrency: 5 users x 200 requests -> exactly 50 each", per == [50] * 5, per)

# =============== sliding window counter ===============
avoid_hour_edge()
key = k(); res = [swc(key, 100, H) for _ in range(100)]
check("SWC: 100 allowed in a window, then rejected", all(x[0] == 1 for x in res) and swc(key, 100, H)[0] == 0)

key = k(); a = swc(key, 5, H, 3); b = swc(key, 5, H, 3); c = swc(key, 5, H, 2)
check("SWC rejected request consumes nothing (3 ok, 3 rejected, 2 ok)", (a[0], b[0], c[0]) == (1, 0, 1), (a, b, c))

key = k(); [swc(key, 10, 300) for _ in range(10)]; time.sleep(0.75)   # > 2 windows idle
check("SWC: after 2+ idle windows the full quota is available again", sum(swc(key, 10, 300)[0] for _ in range(10)) == 10)

key = k(); swc(key, 10, H); ttl = r.pttl(key)
check("SWC TTL <= 2 windows", 0 < ttl <= 2 * H, ttl)

# carry-over: 10 requests at the end of a 2s window, then right after the boundary the estimate is still ~full
W = 2000; key = k()
wait_phase(W, 1600, 1750); [swc(key, 10, W) for _ in range(10)]
while now_ms() % W > 100: time.sleep(0.002)          # now just after the boundary
t1 = now_ms() % W; blocked = swc(key, 10, W)
before_half = None
check("SWC carry-over: right after the boundary (phase %dms) requests are still rejected" % t1, blocked[0] == 0, blocked)
retry = blocked[2]
time.sleep(max(0, retry * 0.5 / 1000)); early = swc(key, 10, W)
time.sleep(retry * 0.5 / 1000 + 0.04); late = swc(key, 10, W)
check("SWC retry_after (%dms): still rejected at 50%% of it, allowed shortly after it" % retry, early[0] == 0 and late[0] == 1, (early, late))

avoid_hour_edge()
key = k()
with ThreadPoolExecutor(100) as ex: out = list(ex.map(lambda _: swc(key, 100, H)[0], range(1000)))
check("SWC concurrency: 1000 simultaneous requests, one user -> EXACTLY 100 allowed", sum(out) == 100, sum(out))

a, b = k(), k(); [swc(a, 3, H) for _ in range(3)]
check("SWC isolation: user A exhausted, user B fine", swc(a, 3, H)[0] == 0 and swc(b, 3, H)[0] == 1)

# =============== measured boundary-burst comparison ===============
# limit 10 per 2s window. 10 requests in the last ~250ms of a window, 10 more right after the boundary.
W, LIMIT = 2000, 10
for attempt in range(3):
    kf, kl, kc = k(), k(), k()
    wait_phase(W, 1500, 1650)
    w_id = now_ms() // W
    first = {n: sum(f(key, LIMIT, W)[0] for _ in range(LIMIT)) for n, f, key in (("fixed", fw, kf), ("log", swl, kl), ("counter", swc, kc))}
    if now_ms() // W != w_id: continue          # burst straddled the boundary; retry
    while now_ms() % W > 150: time.sleep(0.002)
    second = {n: sum(f(key, LIMIT, W)[0] for _ in range(LIMIT)) for n, f, key in (("fixed", fw, kf), ("log", swl, kl), ("counter", swc, kc))}
    break
total = {n: first[n] + second[n] for n in first}
print("\nBOUNDARY BURST (limit=%d per %dms window; 2 bursts of %d requests ~%dms apart): allowed total = %s" %
      (LIMIT, W, LIMIT, 150 + 350, total))
check("Boundary: fixed window lets ~2x the limit through (the known weakness)", total["fixed"] == 2 * LIMIT, total)
check("Boundary: sliding window log never exceeds the limit", total["log"] == LIMIT, total)
check("Boundary: sliding window counter stays at the limit here", total["counter"] <= LIMIT, total)

# =============== measured accuracy trade-off of the counter ===============
# The counter assumes the previous window was evenly spread. If a burst sat at the END of it, the counter
# under-counts it and admits extra requests mid-window. The log is exact. Measured here, not assumed.
W, LIMIT = 2000, 10
kl, kc = k(), k()
wait_phase(W, 1650, 1750)
for key, f in ((kl, swl), (kc, swc)):
    [f(key, LIMIT, W) for _ in range(LIMIT)]
wait_phase(W, 1000, 1030)                      # about half way into the next window
log_extra = sum(swl(kl, LIMIT, W)[0] for _ in range(LIMIT))
cnt_extra = sum(swc(kc, LIMIT, W)[0] for _ in range(LIMIT))
print("\nMID-WINDOW AFTER AN END-OF-WINDOW BURST (limit=%d): extra requests admitted -> log=%d counter=%d" % (LIMIT, log_extra, cnt_extra))
check("Accuracy: log admits nothing extra (exact); counter admits a bounded extra amount (<= limit)",
      log_extra == 0 and 0 <= cnt_extra <= LIMIT, (log_extra, cnt_extra))

print("\n%d passed, %d failed" % (passed, failed)); sys.exit(1 if failed else 0)
