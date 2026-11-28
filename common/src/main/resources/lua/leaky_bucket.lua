-- Leaky bucket as a METER (policing): requests are "water" poured into a bucket that leaks at a constant rate.
-- Admitted immediately if there is room, rejected if the bucket would overflow.
-- KEYS[1] : hash (fields: level, ts)       one key per subject => one Redis slot, one atomic script
-- ARGV[1] : capacity (max water, i.e. burst tolerance)
-- ARGV[2] : leak rate per second (sustained throughput)
-- ARGV[3] : permits requested (>= 1)
-- Race-free across gateways because the whole read-modify-write is one Lua script (Redis runs scripts one at a time)
-- and because time comes from Redis TIME, not from the callers.
-- Returns {allowed(0/1), remaining_room, retry_after_ms, ms_until_empty}
local key      = KEYS[1]
local capacity = tonumber(ARGV[1])
local rate     = tonumber(ARGV[2])
local permits  = tonumber(ARGV[3])

local t      = redis.call("TIME")
local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)

local data  = redis.call("HMGET", key, "level", "ts")
local level = tonumber(data[1])
local ts    = tonumber(data[2])
if level == nil or ts == nil then
  level = 0
  ts    = now_ms
end

-- Leak for the elapsed time (never negative: guards against the clock moving backwards after a failover).
level = math.max(0, level - (math.max(0, now_ms - ts) * rate) / 1000)

if level + permits > capacity then
  redis.call("HSET", key, "level", string.format("%.6f", level), "ts", now_ms)
  redis.call("PEXPIRE", key, math.ceil((level * 1000) / rate) + 1000)
  local retry = math.max(1, math.ceil(((level + permits - capacity) * 1000) / rate))
  return { 0, math.max(0, math.floor(capacity - level)), retry, math.ceil((level * 1000) / rate) }
end

level = level + permits
redis.call("HSET", key, "level", string.format("%.6f", level), "ts", now_ms)
-- Once the bucket has fully leaked the state equals "no key", so expiring then loses nothing.
redis.call("PEXPIRE", key, math.ceil((level * 1000) / rate) + 1000)
return { 1, math.max(0, math.floor(capacity - level)), 0, math.ceil((level * 1000) / rate) }
