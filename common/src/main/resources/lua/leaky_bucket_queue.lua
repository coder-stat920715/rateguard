-- Leaky bucket as a QUEUE (shaping): admitted requests are released at a constant rate, one every 1000/rate ms,
-- so bursts are smoothed instead of passed through. The queue is VIRTUAL: Redis only stores the time at which the
-- last queued request will be released ("next free slot"); the gateway holds the request for `delay_ms` without
-- blocking a thread. This gives an exactly-ordered, race-free distributed queue with O(1) state and no worker.
-- KEYS[1] : string holding next_free_ms (float)
-- ARGV[1] : capacity = max number of requests allowed to be waiting (queue depth)
-- ARGV[2] : leak/processing rate per second
-- ARGV[3] : permits requested (>= 1)
-- A request is rejected when the queue is full. Returns
--   {allowed(0/1), remaining_queue_slots, retry_after_ms, ms_until_queue_empty, delay_ms, release_slot_ms}
local key      = KEYS[1]
local capacity = tonumber(ARGV[1])
local rate     = tonumber(ARGV[2])
local permits  = tonumber(ARGV[3])
local interval = 1000 / rate

local t      = redis.call("TIME")
local now_ms = tonumber(t[1]) * 1000 + tonumber(t[2]) / 1000

local next_free = tonumber(redis.call("GET", key))
if next_free == nil or next_free < now_ms then
  next_free = now_ms                      -- queue is empty
end

local queued = (next_free - now_ms) / interval   -- requests currently waiting ahead of this one

if queued + permits > capacity then
  local retry = math.max(1, math.ceil((queued + permits - capacity) * interval))
  return { 0, math.max(0, math.floor(capacity - queued)), retry, math.ceil(next_free - now_ms), 0, 0 }
end

local slot = next_free                                 -- this request is released at the current end of the queue
local new_next_free = slot + permits * interval
redis.call("SET", key, string.format("%.3f", new_next_free), "PX", math.ceil(new_next_free - now_ms) + 1000)
return { 1, math.max(0, math.floor(capacity - queued - permits)), 0, math.ceil(new_next_free - now_ms),
         math.ceil(slot - now_ms), math.floor(slot) }
