package com.skyops.service;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Per-gate distributed lock on Redisson's RLock. Calling tryLock without a lease time enables the
 * Redisson watchdog: the lock is renewed while the holder is alive and released automatically if
 * the holder's JVM dies. If Redis is unreachable we degrade to "no lock": the PostgreSQL exclusion
 * constraint still guarantees no double booking, we only lose the cheap fast path.
 */
@Component
public class GateLock {
    static final String HELD = "held";
    static final String DEGRADED = "degraded";
    private static final Logger log = LoggerFactory.getLogger(GateLock.class);

    private final RedissonClient redisson;

    public GateLock(RedissonClient redisson) { this.redisson = redisson; }

    public Optional<String> acquire(long gateId, Duration maxWait) {
        try {
            RLock lock = redisson.getLock(key(gateId));
            return lock.tryLock(maxWait.toMillis(), TimeUnit.MILLISECONDS) ? Optional.of(HELD) : Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (RuntimeException e) {
            log.warn("Redis unavailable, continuing without lock: {}", e.getMessage());
            return Optional.of(DEGRADED);
        }
    }

    public void release(long gateId, String token) {
        if (!HELD.equals(token)) return;
        try {
            RLock lock = redisson.getLock(key(gateId));
            if (lock.isHeldByCurrentThread()) lock.unlock();
        } catch (RuntimeException e) {
            log.warn("Could not release lock for gate {}: {}", gateId, e.getMessage());
        }
    }

    private static String key(long gateId) { return "lock:gate:" + gateId; }
}
