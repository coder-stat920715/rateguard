package com.rateguard.apigateway.ratelimit;

import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

/** Loads the Lua scripts that live in the common module. Scripts are sent via EVALSHA (with automatic EVAL fallback). */
public final class LuaScripts {

    private LuaScripts() {
    }

    public static RedisScript<List> tokenBucket() {
        return load("lua/token_bucket.lua");
    }

    public static RedisScript<List> fixedWindow() {
        return load("lua/fixed_window.lua");
    }

    public static RedisScript<List> multiPolicy() {
        return load("lua/multi_policy.lua");
    }

    public static RedisScript<List> leakyBucket() {
        return load("lua/leaky_bucket.lua");
    }

    public static RedisScript<List> leakyBucketQueue() {
        return load("lua/leaky_bucket_queue.lua");
    }

    public static RedisScript<List> slidingWindowLog() {
        return load("lua/sliding_window_log.lua");
    }

    public static RedisScript<List> slidingWindowCounter() {
        return load("lua/sliding_window_counter.lua");
    }

    @SuppressWarnings("rawtypes")
    private static RedisScript<List> load(String path) {
        DefaultRedisScript<List> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource(path));
        script.setResultType(List.class);
        return script;
    }
}
