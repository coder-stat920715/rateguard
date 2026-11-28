-- Sliding window COUNTER: approximate, O(1) memory. Estimates the rolling count as
--   previous_window_count * (fraction of the previous window still inside the rolling window) + current_window_count
-- Assumes requests were spread evenly across the previous window.
-- KEYS[1] : hash (fields: start, cur, prev) - ONE key per subject (cluster-safe)
-- ARGV[1] : limit per window     ARGV[2] : window length in ms     ARGV[3] : permits requested (>= 1)
-- A rejected request consumes nothing. Returns {allowed(0/1), remaining, retry_after_ms, ms_until_window_end}
local key       = KEYS[1]
local limit     = tonumber(ARGV[1])
local window_ms = tonumber(ARGV[2])
local permits   = tonumber(ARGV[3])

local t      = redis.call("TIME")
local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)

local win_start = now_ms - (now_ms % window_ms)
local elapsed   = now_ms - win_start

local data  = redis.call("HMGET", key, "start", "cur", "prev")
local start = tonumber(data[1])
local cur   = tonumber(data[2]) or 0
local prev  = tonumber(data[3]) or 0

-- Roll the windows forward.
if start == nil or start > win_start then
  cur, prev = 0, 0                       -- no state (or clock went backwards): start clean
elseif start == win_start - window_ms then
  prev, cur = cur, 0                     -- exactly one window passed
elseif start < win_start - window_ms then
  prev, cur = 0, 0                       -- idle for 2+ windows: nothing from the past counts any more
end

local weight    = (window_ms - elapsed) / window_ms
local estimated = prev * weight + cur
local to_end    = window_ms - elapsed

if estimated + permits > limit then
  local retry
  if cur + permits <= limit then
    -- Current window has room; wait until the previous window weighs little enough.
    local e = window_ms * (1 - (limit - cur - permits) / prev)
    retry = math.ceil(e - elapsed)
  else
    -- Current window alone is too full: wait for the boundary, then for that window to decay as "previous".
    local e = window_ms * (1 - (limit - permits) / cur)
    retry = to_end + math.ceil(math.max(0, e))
  end
  retry = math.max(1, retry)
  return { 0, math.max(0, math.floor(limit - estimated)), retry, to_end }
end

cur = cur + permits
redis.call("HSET", key, "start", win_start, "cur", cur, "prev", prev)
redis.call("PEXPIRE", key, window_ms * 2)   -- state is irrelevant 2 windows after the last write
return { 1, math.max(0, math.floor(limit - (prev * weight + cur))), 0, to_end }
