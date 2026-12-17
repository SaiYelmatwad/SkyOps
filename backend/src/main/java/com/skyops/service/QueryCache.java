package com.skyops.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Cache-aside with O(1) invalidation. Every key embeds a global version number; a write just
 * increments the version, which orphans all cached reads at once (they expire via TTL).
 * The version is read BEFORE loading from the database, so a slow reader that raced with a write
 * stores its (stale) result under the old version, where nobody will ever read it.
 * Redis failures never propagate: they degrade to a database read.
 */
@Component
public class QueryCache {
    private static final Logger log = LoggerFactory.getLogger(QueryCache.class);
    private static final String VERSION_KEY = "cache:version";

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final boolean enabled;

    public QueryCache(StringRedisTemplate redis, ObjectMapper mapper,
                      @Value("${skyops.cache.enabled:true}") boolean enabled) {
        this.redis = redis;
        this.mapper = mapper;
        this.enabled = enabled;
    }

    public <T> CacheResult<T> get(String name, String suffix, Duration ttl, TypeReference<T> type,
                                  Supplier<T> loader, boolean useCache) {
        long start = System.nanoTime();
        String key = null;
        if (enabled && useCache) {
            try {
                key = "cache:" + name + ":v" + currentVersion() + ":" + suffix;
                String json = redis.opsForValue().get(key);
                if (json != null) {
                    return new CacheResult<>(mapper.readValue(json, type), true, elapsedMs(start));
                }
            } catch (Exception e) {
                log.warn("Cache read failed for {}: {}", name, e.getMessage());
            }
        }
        T value = loader.get();
        if (key != null) {
            try {
                long jitter = ThreadLocalRandom.current().nextLong(ttl.toSeconds() / 5 + 1); // avoid synchronized expiry
                redis.opsForValue().set(key, mapper.writeValueAsString(value), ttl.plusSeconds(jitter));
            } catch (Exception e) {
                log.warn("Cache write failed for {}: {}", name, e.getMessage());
            }
        }
        return new CacheResult<>(value, false, elapsedMs(start));
    }

    /** Called after every committed write. */
    public void invalidateAll() {
        if (!enabled) return;
        try {
            redis.opsForValue().increment(VERSION_KEY);
        } catch (Exception e) {
            log.warn("Cache invalidation failed: {}", e.getMessage());
        }
    }

    private String currentVersion() {
        String v = redis.opsForValue().get(VERSION_KEY);
        return v == null ? "0" : v;
    }

    private static double elapsedMs(long startNanos) { return (System.nanoTime() - startNanos) / 1_000_000.0; }
}
