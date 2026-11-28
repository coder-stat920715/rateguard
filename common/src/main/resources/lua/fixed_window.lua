-- Fixed window counter, atomic across all gateway instances.
-- KEYS[1] : counter hash (fields: start, count) - ONE key per subject; the window start is stored inside it
--           so every gateway derives the same window from Redis TIME (no clock-skew disagreement, cluster-safe).
-- ARGV[1] : limit per window
-- ARGV[2] : window length in milliseconds
-- ARGV[3] : permits requested (>= 1)
-- A rejected request consumes nothing. Returns {allowed(0/1), remaining, retry_after_ms, ms_until_reset}
local key       = KEYS[1]
local limit     = tonumber(ARGV[1])
local window_ms = tonumber(ARGV[2])
local permits   = tonumber(ARGV[3])

local t      = redis.call("TIME")
local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)

-- Windows are aligned to the epoch, so all instances agree on boundaries.
local win_start = now_ms - (now_ms % window_ms)
local reset_ms  = win_start + window_ms - now_ms

local data  = redis.call("HMGET", key, "start", "count")
local count = 0
if tonumber(data[1]) == win_start then
  count = tonumber(data[2]) or 0
end

if count + permits > limit then
  return { 0, math.max(0, limit - count), reset_ms, reset_ms }
end

count = count + permits
redis.call("HSET", key, "start", win_start, "count", count)
-- The counter is meaningless after the window ends, so expiry cannot lose live state.
redis.call("PEXPIRE", key, window_ms)
return { 1, limit - count, 0, reset_ms }
