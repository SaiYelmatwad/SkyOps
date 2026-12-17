package com.skyops.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

@ExtendWith(MockitoExtension.class)
class QueryCacheTest {
    private static final TypeReference<List<String>> TYPE = new TypeReference<>() {};
    private static final Duration TTL = Duration.ofSeconds(60);

    @Mock StringRedisTemplate redis;
    @Mock ValueOperations<String, String> ops;
    ObjectMapper mapper = new ObjectMapper();
    QueryCache cache;
    AtomicInteger loads = new AtomicInteger();

    @BeforeEach
    void setUp() { cache = new QueryCache(redis, mapper, true); }

    private List<String> load() { loads.incrementAndGet(); return List.of("db"); }

    @Test
    void miss_loadsFromDatabaseAndStoresUnderCurrentVersionWithJitteredTtl() {
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.get("cache:version")).thenReturn("3");
        when(ops.get("cache:sched:v3:x")).thenReturn(null);

        CacheResult<List<String>> r = cache.get("sched", "x", TTL, TYPE, this::load, true);

        assertFalse(r.hit());
        assertEquals(List.of("db"), r.value());
        ArgumentCaptor<Duration> ttl = ArgumentCaptor.forClass(Duration.class);
        verify(ops).set(eq("cache:sched:v3:x"), eq("[\"db\"]"), ttl.capture());
        assertTrue(ttl.getValue().getSeconds() >= 60 && ttl.getValue().getSeconds() <= 72);
    }

    @Test
    void hit_returnsCachedValueWithoutLoading() throws Exception {
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.get("cache:version")).thenReturn(null); // never invalidated yet -> version 0
        when(ops.get("cache:sched:v0:x")).thenReturn(mapper.writeValueAsString(List.of("cached")));

        CacheResult<List<String>> r = cache.get("sched", "x", TTL, TYPE, this::load, true);

        assertTrue(r.hit());
        assertEquals(List.of("cached"), r.value());
        assertEquals(0, loads.get());
    }

    @Test
    void useCacheFalse_bypassesRedisCompletely() {
        CacheResult<List<String>> r = cache.get("sched", "x", TTL, TYPE, this::load, false);

        assertFalse(r.hit());
        assertEquals(1, loads.get());
        verifyNoInteractions(redis);
    }

    @Test
    void disabled_bypassesRedisCompletely() {
        QueryCache off = new QueryCache(redis, mapper, false);

        off.get("sched", "x", TTL, TYPE, this::load, true);
        off.invalidateAll();

        verifyNoInteractions(redis);
    }

    @Test
    void redisFailure_fallsBackToDatabase() {
        when(redis.opsForValue()).thenThrow(new RuntimeException("down"));

        CacheResult<List<String>> r = cache.get("sched", "x", TTL, TYPE, this::load, true);

        assertEquals(List.of("db"), r.value());
        assertFalse(r.hit());
    }

    @Test
    void corruptCacheEntry_isTreatedAsMissAndOverwritten() {
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.get("cache:version")).thenReturn("1");
        when(ops.get("cache:sched:v1:x")).thenReturn("not-json");

        CacheResult<List<String>> r = cache.get("sched", "x", TTL, TYPE, this::load, true);

        assertFalse(r.hit());
        verify(ops).set(eq("cache:sched:v1:x"), anyString(), any(Duration.class));
    }

    @Test
    void invalidateAll_incrementsGlobalVersion() {
        when(redis.opsForValue()).thenReturn(ops);

        cache.invalidateAll();

        verify(ops).increment("cache:version");
    }

    @Test
    void invalidateAll_redisFailure_isSwallowed() {
        when(redis.opsForValue()).thenThrow(new RuntimeException("down"));
        assertDoesNotThrow(() -> cache.invalidateAll());
    }
}
