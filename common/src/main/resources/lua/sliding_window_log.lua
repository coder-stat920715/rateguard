-- Sliding window LOG: exact. Every accepted request is stored as a member of a sorted set (score = Redis time in ms).
-- KEYS[1] : sorted set
-- ARGV[1] : limit per window
-- ARGV[2] : window length in ms
-- ARGV[3] : permits requested (>= 1)
-- ARGV[4] : unique request id (members must be unique even for requests in the same millisecond)
-- The window is the half-open interval (now - window, now]. A rejected request stores nothing.
-- Memory is O(limit) per key. Returns {allowed(0/1), remaining, retry_after_ms, ms_until_fully_clear}
local key       = KEYS[1]
local limit     = tonumber(ARGV[1])
local window_ms = tonumber(ARGV[2])
local permits   = tonumber(ARGV[3])
local req_id    = ARGV[4]

local t      = redis.call("TIME")
local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)

-- Drop everything that has left the window.
redis.call("ZREMRANGEBYSCORE", key, "-inf", now_ms - window_ms)
local count = redis.call("ZCARD", key)

if count + permits > limit then
  -- The request fits once (count + permits - limit) of the oldest entries have expired.
  local need   = count + permits - limit
  local oldest = redis.call("ZRANGE", key, need - 1, need - 1, "WITHSCORES")
  local retry  = math.max(1, tonumber(oldest[2]) + window_ms - now_ms)
  local newest = redis.call("ZRANGE", key, -1, -1, "WITHSCORES")
  local clear  = math.max(retry, tonumber(newest[2]) + window_ms - now_ms)
  return { 0, math.max(0, limit - count), retry, clear }
end

for i = 1, permits do
  redis.call("ZADD", key, now_ms, req_id .. ":" .. i)
end
redis.call("PEXPIRE", key, window_ms)
return { 1, limit - count - permits, 0, window_ms }
