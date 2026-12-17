package com.skyops.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.net.URI;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.ResponseEntity;

@ExtendWith(MockitoExtension.class)
class IdempotencyServiceTest {
    private static final Instant S = Instant.parse("2026-01-01T10:00:00Z");
    private static final Instant E = Instant.parse("2026-01-01T11:00:00Z");
    private static final AssignmentDto DTO = new AssignmentDto(7L, 1L, "SK101", S, E, "ON_TIME", 0);

    @Mock StringRedisTemplate redis;
    @Mock ValueOperations<String, String> ops;
    ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());
    IdempotencyService service;
    AtomicInteger executions = new AtomicInteger();

    @BeforeEach
    void setUp() { service = new IdempotencyService(redis, mapper); }

    private ResponseEntity<AssignmentDto> created() {
        executions.incrementAndGet();
        return ResponseEntity.created(URI.create("/api/v1/assignments/7")).body(DTO);
    }

    private String storedWith(String fingerprint) throws Exception {
        return mapper.writeValueAsString(new IdempotencyService.Stored(
                201, "/api/v1/assignments/7", mapper.writeValueAsString(DTO), fingerprint));
    }

    @Test
    void firstRequest_executesAndStoresExactResponseFor24Hours() {
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent("idem:k1", "IN_PROGRESS|fp1", IdempotencyService.INFLIGHT_TTL)).thenReturn(true);

        ResponseEntity<AssignmentDto> response = service.execute("k1", "fp1", this::created);

        assertEquals(201, response.getStatusCode().value());
        assertEquals(1, executions.get());
        verify(ops).set(eq("idem:k1"), anyString(), eq(IdempotencyService.RESULT_TTL));
    }

    @Test
    void retry_replaysStoredResponseWithoutExecutingAgain() throws Exception {
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent(eq("idem:k1"), anyString(), any())).thenReturn(false);
        when(ops.get("idem:k1")).thenReturn(storedWith("fp1"));

        ResponseEntity<AssignmentDto> response = service.execute("k1", "fp1", this::created);

        assertEquals(0, executions.get());
        assertEquals(201, response.getStatusCode().value());
        assertEquals("true", response.getHeaders().getFirst("Idempotent-Replay"));
        assertEquals("/api/v1/assignments/7", response.getHeaders().getLocation().toString());
        assertEquals(DTO, response.getBody());
    }

    @Test
    void sameKeyDifferentRequest_isRejectedWith422AndNotExecuted() throws Exception {
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent(eq("idem:k1"), anyString(), any())).thenReturn(false);
        when(ops.get("idem:k1")).thenReturn(storedWith("fp1"));

        assertThrows(UnprocessableException.class, () -> service.execute("k1", "other-fingerprint", this::created));
        assertEquals(0, executions.get());
    }

    @Test
    void retryWhileFirstStillRunning_isRejectedWith409() {
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent(eq("idem:k1"), anyString(), any())).thenReturn(false);
        when(ops.get("idem:k1")).thenReturn("IN_PROGRESS|fp1");

        assertThrows(ConflictException.class, () -> service.execute("k1", "fp1", this::created));
        assertEquals(0, executions.get());
    }

    @Test
    void differentRequestWhileFirstStillRunning_isRejectedWith422() {
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent(eq("idem:k1"), anyString(), any())).thenReturn(false);
        when(ops.get("idem:k1")).thenReturn("IN_PROGRESS|fp1");

        assertThrows(UnprocessableException.class, () -> service.execute("k1", "fp2", this::created));
    }

    @Test
    void markerExpiredBetweenChecks_isTreatedAsStillProcessing() {
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent(eq("idem:k1"), anyString(), any())).thenReturn(false);
        when(ops.get("idem:k1")).thenReturn(null);

        assertThrows(ConflictException.class, () -> service.execute("k1", "fp1", this::created));
    }

    @Test
    void failedAction_releasesKeySoClientCanRetry() {
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.setIfAbsent(eq("idem:k1"), anyString(), any())).thenReturn(true);

        assertThrows(ConflictException.class, () -> service.execute("k1", "fp1", () -> {
            throw new ConflictException("Gate is already assigned during that time");
        }));

        verify(redis).delete("idem:k1");
    }

    @Test
    void redisDown_failsOpenAndStillExecutes() {
        when(redis.opsForValue()).thenThrow(new RuntimeException("down"));

        ResponseEntity<AssignmentDto> response = service.execute("k1", "fp1", this::created);

        assertEquals(201, response.getStatusCode().value());
        assertEquals(1, executions.get());
    }

    @Test
    void fingerprint_isStableAndSensitiveToEveryField() {
        AssignmentRequest base = new AssignmentRequest(1L, "SK101", S, E);

        assertEquals(IdempotencyService.fingerprint(base), IdempotencyService.fingerprint(new AssignmentRequest(1L, " SK101 ", S, E)));
        assertNotEquals(IdempotencyService.fingerprint(base), IdempotencyService.fingerprint(new AssignmentRequest(2L, "SK101", S, E)));
        assertNotEquals(IdempotencyService.fingerprint(base), IdempotencyService.fingerprint(new AssignmentRequest(1L, "SK102", S, E)));
        assertNotEquals(IdempotencyService.fingerprint(base), IdempotencyService.fingerprint(new AssignmentRequest(1L, "SK101", S.plusSeconds(1), E)));
        assertNotEquals(IdempotencyService.fingerprint(base), IdempotencyService.fingerprint(new AssignmentRequest(1L, "SK101", S, E.plusSeconds(1))));
    }
}
