package com.skyops.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;

@ExtendWith(MockitoExtension.class)
class GateLockTest {
    @Mock RedissonClient redisson;
    @Mock RLock rlock;
    @InjectMocks GateLock lock;

    @Test
    void acquire_succeedsWhenLockFree() throws Exception {
        when(redisson.getLock("lock:gate:1")).thenReturn(rlock);
        when(rlock.tryLock(anyLong(), eq(TimeUnit.MILLISECONDS))).thenReturn(true);

        assertEquals(Optional.of(GateLock.HELD), lock.acquire(1L, Duration.ofMillis(100)));
    }

    @Test
    void acquire_timesOutWhenLockHeldByAnother() throws Exception {
        when(redisson.getLock("lock:gate:1")).thenReturn(rlock);
        when(rlock.tryLock(anyLong(), eq(TimeUnit.MILLISECONDS))).thenReturn(false);

        assertTrue(lock.acquire(1L, Duration.ofMillis(30)).isEmpty());
    }

    @Test
    void acquire_redisDown_degradesInsteadOfFailing() {
        when(redisson.getLock("lock:gate:1")).thenThrow(new RuntimeException("connection refused"));

        assertEquals(Optional.of(GateLock.DEGRADED), lock.acquire(1L, Duration.ofMillis(30)));
    }

    @Test
    void acquire_interrupted_returnsEmptyAndKeepsInterruptFlag() throws Exception {
        when(redisson.getLock("lock:gate:1")).thenReturn(rlock);
        when(rlock.tryLock(anyLong(), eq(TimeUnit.MILLISECONDS))).thenThrow(new InterruptedException());

        assertTrue(lock.acquire(1L, Duration.ofMillis(30)).isEmpty());
        assertTrue(Thread.interrupted()); // also clears the flag for later tests
    }

    @Test
    void release_unlocksWhenHeldByCurrentThread() {
        when(redisson.getLock("lock:gate:1")).thenReturn(rlock);
        when(rlock.isHeldByCurrentThread()).thenReturn(true);

        lock.release(1L, GateLock.HELD);

        verify(rlock).unlock();
    }

    @Test
    void release_doesNotUnlockWhenNotHeld() {
        when(redisson.getLock("lock:gate:1")).thenReturn(rlock);
        when(rlock.isHeldByCurrentThread()).thenReturn(false);

        lock.release(1L, GateLock.HELD);

        verify(rlock, never()).unlock();
    }

    @Test
    void release_degradedToken_doesNotTouchRedis() {
        lock.release(1L, GateLock.DEGRADED);
        verifyNoInteractions(redisson);
    }

    @Test
    void release_redisFailure_isSwallowed() {
        when(redisson.getLock("lock:gate:1")).thenThrow(new RuntimeException("down"));
        assertDoesNotThrow(() -> lock.release(1L, GateLock.HELD));
    }
}
