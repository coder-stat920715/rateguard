-- Token bucket, atomic across all gateway instances (a Redis script runs without interleaving).
-- KEYS[1] : bucket hash  (fields: tokens, ts)
-- ARGV[1] : capacity (max tokens, also the burst size)
-- ARGV[2] : refill rate in tokens per second (may be fractional)
-- ARGV[3] : permits requested (>= 1)
-- Time comes from Redis TIME, never from the caller, so gateway clock skew cannot change the outcome.
-- Returns {allowed(0/1), remaining_tokens, retry_after_ms, ms_until_full}
local key      = KEYS[1]
local capacity = tonumber(ARGV[1])
local rate     = tonumber(ARGV[2])
local permits  = tonumber(ARGV[3])

local t      = redis.call("TIME")
local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)

local data   = redis.call("HMGET", key, "tokens", "ts")
local tokens = tonumber(data[1])
local ts     = tonumber(data[2])

if tokens == nil or ts == nil then
  tokens = capacity          -- a missing key is a full bucket
  ts     = now_ms
end

-- Refill for the elapsed time. max(0, ...) protects against the clock moving backwards (e.g. after failover).
local elapsed = math.max(0, now_ms - ts)
tokens = math.min(capacity, tokens + (elapsed * rate) / 1000)

local allowed  = 0
local retry_ms = 0
if tokens >= permits then
  tokens  = tokens - permits
  allowed = 1
else
  retry_ms = math.ceil(((permits - tokens) * 1000) / rate)
end

redis.call("HSET", key, "tokens", string.format("%.6f", tokens), "ts", now_ms)
-- After the time needed to fill completely, the stored state equals "no key", so it is safe to expire then.
local full_ms = math.ceil((capacity * 1000) / rate)
redis.call("PEXPIRE", key, full_ms + 1000)

local until_full_ms = math.ceil(((capacity - tokens) * 1000) / rate)
return { allowed, math.floor(tokens), retry_ms, until_full_ms }
