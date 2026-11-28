-- Combined policies in ONE atomic call: check every policy first (read-only), and only if ALL pass, commit ALL.
-- A request rejected by policy B therefore never consumes quota from policy A.
-- KEYS[i]   : state key of policy i (all keys must live on the same Redis node: standalone/Sentinel, or one cluster slot)
-- ARGV[1]   : N (number of policies)       ARGV[2] : unique request id (sliding-log member prefix)
-- ARGV[3..] : 4 values per policy:  algo (tb|lb|fw|swl|swc), limit/capacity, param, permits
--             param = refill/leak rate per second for tb and lb; window length in ms for fw, swl, swc
-- State layout is IDENTICAL to the single-policy scripts, so the two can be mixed on the same keys.
-- Returns {allowed(0/1), decisive_policy_index(0-based), remaining, retry_after_ms, ms_until_reset}
--   rejected: the rejecting policy with the longest wait (the caller must wait for the slowest one)
--   allowed : the most restrictive policy (fewest remaining) - the one the RateLimit headers should describe
local N      = tonumber(ARGV[1])
local req_id = ARGV[2]

local t      = redis.call("TIME")
local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)

local peek = {}

peek.tb = function(key, capacity, rate, permits)
  local d = redis.call("HMGET", key, "tokens", "ts")
  local tokens, ts = tonumber(d[1]), tonumber(d[2])
  if tokens == nil or ts == nil then tokens = capacity; ts = now_ms end
  tokens = math.min(capacity, tokens + (math.max(0, now_ms - ts) * rate) / 1000)
  local p = {}
  if tokens >= permits then
    local left = tokens - permits
    p.ok, p.remaining, p.retry_ms = true, math.floor(left), 0
    p.reset_ms = math.ceil(((capacity - left) * 1000) / rate)
    p.apply = function()
      redis.call("HSET", key, "tokens", string.format("%.6f", left), "ts", now_ms)
      redis.call("PEXPIRE", key, math.ceil((capacity * 1000) / rate) + 1000)
    end
  else
    p.ok, p.remaining = false, math.floor(tokens)
    p.retry_ms = math.ceil(((permits - tokens) * 1000) / rate)
    p.reset_ms = math.ceil(((capacity - tokens) * 1000) / rate)
  end
  return p
end

peek.lb = function(key, capacity, rate, permits)
  local d = redis.call("HMGET", key, "level", "ts")
  local level, ts = tonumber(d[1]), tonumber(d[2])
  if level == nil or ts == nil then level = 0; ts = now_ms end
  level = math.max(0, level - (math.max(0, now_ms - ts) * rate) / 1000)
  local p = {}
  if level + permits > capacity then
    p.ok, p.remaining = false, math.max(0, math.floor(capacity - level))
    p.retry_ms = math.max(1, math.ceil(((level + permits - capacity) * 1000) / rate))
    p.reset_ms = math.ceil((level * 1000) / rate)
  else
    local nl = level + permits
    p.ok, p.remaining, p.retry_ms = true, math.max(0, math.floor(capacity - nl)), 0
    p.reset_ms = math.ceil((nl * 1000) / rate)
    p.apply = function()
      redis.call("HSET", key, "level", string.format("%.6f", nl), "ts", now_ms)
      redis.call("PEXPIRE", key, math.ceil((nl * 1000) / rate) + 1000)
    end
  end
  return p
end

peek.fw = function(key, limit, window_ms, permits)
  local win_start = now_ms - (now_ms % window_ms)
  local reset_ms  = win_start + window_ms - now_ms
  local d = redis.call("HMGET", key, "start", "count")
  local count = 0
  if tonumber(d[1]) == win_start then count = tonumber(d[2]) or 0 end
  local p = {}
  if count + permits > limit then
    p.ok, p.remaining, p.retry_ms, p.reset_ms = false, math.max(0, limit - count), reset_ms, reset_ms
  else
    p.ok, p.remaining, p.retry_ms, p.reset_ms = true, limit - count - permits, 0, reset_ms
    p.apply = function()
      redis.call("HSET", key, "start", win_start, "count", count + permits)
      redis.call("PEXPIRE", key, window_ms)
    end
  end
  return p
end

peek.swl = function(key, limit, window_ms, permits)
  redis.call("ZREMRANGEBYSCORE", key, "-inf", now_ms - window_ms)   -- dropping expired entries never changes the outcome
  local count = redis.call("ZCARD", key)
  local p = {}
  if count + permits > limit then
    local need   = count + permits - limit
    local oldest = redis.call("ZRANGE", key, need - 1, need - 1, "WITHSCORES")
    local newest = redis.call("ZRANGE", key, -1, -1, "WITHSCORES")
    p.ok, p.remaining = false, math.max(0, limit - count)
    p.retry_ms = math.max(1, tonumber(oldest[2]) + window_ms - now_ms)
    p.reset_ms = math.max(p.retry_ms, tonumber(newest[2]) + window_ms - now_ms)
  else
    p.ok, p.remaining, p.retry_ms, p.reset_ms = true, limit - count - permits, 0, window_ms
    p.apply = function()
      for i = 1, permits do redis.call("ZADD", key, now_ms, req_id .. ":" .. i) end
      redis.call("PEXPIRE", key, window_ms)
    end
  end
  return p
end

peek.swc = function(key, limit, window_ms, permits)
  local win_start = now_ms - (now_ms % window_ms)
  local elapsed   = now_ms - win_start
  local d = redis.call("HMGET", key, "start", "cur", "prev")
  local start, cur, prev = tonumber(d[1]), tonumber(d[2]) or 0, tonumber(d[3]) or 0
  if start == nil or start > win_start then cur, prev = 0, 0
  elseif start == win_start - window_ms then prev, cur = cur, 0
  elseif start < win_start - window_ms then prev, cur = 0, 0 end
  local weight    = (window_ms - elapsed) / window_ms
  local estimated = prev * weight + cur
  local to_end    = window_ms - elapsed
  local p = {}
  if estimated + permits > limit then
    local retry
    if cur + permits <= limit then
      retry = math.ceil(window_ms * (1 - (limit - cur - permits) / prev) - elapsed)
    else
      retry = to_end + math.ceil(math.max(0, window_ms * (1 - (limit - permits) / cur)))
    end
    p.ok, p.remaining, p.retry_ms, p.reset_ms = false, math.max(0, math.floor(limit - estimated)), math.max(1, retry), to_end
  else
    local nc = cur + permits
    p.ok, p.remaining, p.retry_ms, p.reset_ms = true, math.max(0, math.floor(limit - (prev * weight + nc))), 0, to_end
    p.apply = function()
      redis.call("HSET", key, "start", win_start, "cur", nc, "prev", prev)
      redis.call("PEXPIRE", key, window_ms * 2)
    end
  end
  return p
end

-- Phase 1: evaluate everything, write nothing that matters.
local plans = {}
for i = 1, N do
  local base = 2 + (i - 1) * 4
  local fn = peek[ARGV[base + 1]]
  if fn == nil then
    return redis.error_reply("unknown algorithm '" .. tostring(ARGV[base + 1]) .. "' for policy " .. i)
  end
  plans[i] = fn(KEYS[i], tonumber(ARGV[base + 2]), tonumber(ARGV[base + 3]), tonumber(ARGV[base + 4]))
end

local worst = nil
for i = 1, N do
  if not plans[i].ok and (worst == nil or plans[i].retry_ms > plans[worst].retry_ms) then worst = i end
end
if worst ~= nil then
  return { 0, worst - 1, plans[worst].remaining, plans[worst].retry_ms, plans[worst].reset_ms }
end

-- Phase 2: every policy passed, so commit all of them.
local tight = 1
for i = 2, N do
  if plans[i].remaining < plans[tight].remaining then tight = i end
end
for i = 1, N do plans[i].apply() end
return { 1, tight - 1, plans[tight].remaining, 0, plans[tight].reset_ms }
