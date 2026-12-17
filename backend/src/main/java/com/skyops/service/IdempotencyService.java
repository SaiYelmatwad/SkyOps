package com.skyops.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

/**
 * Idempotency-Key support. The first request with a key runs and its exact response (status,
 * Location, body) is stored for 24h; retries replay it without executing again. A retry that arrives
 * while the first is still running gets 409. Reusing a key with a DIFFERENT request body gets 422
 * (the key is bound to a SHA-256 fingerprint of the request). Failed attempts release the key so the
 * client may retry. If Redis is down we fail open (run the action): the DB constraint still prevents
 * double booking.
 */
@Service
public class IdempotencyService {
    static final String IN_PROGRESS = "IN_PROGRESS";
    static final Duration RESULT_TTL = Duration.ofHours(24);
    static final Duration INFLIGHT_TTL = Duration.ofSeconds(60);
    private static final Logger log = LoggerFactory.getLogger(IdempotencyService.class);

    public record Stored(int status, String location, String body, String fingerprint) {}

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;

    public IdempotencyService(StringRedisTemplate redis, ObjectMapper mapper) {
        this.redis = redis;
        this.mapper = mapper;
    }

    /** Stable hash of the request content; two identical requests always produce the same value. */
    public static String fingerprint(AssignmentRequest r) {
        String canonical = r.gateId() + "|" + r.flightNumber().trim() + "|" + r.startTime() + "|" + r.endTime();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public ResponseEntity<AssignmentDto> execute(String key, String fingerprint,
                                                 Supplier<ResponseEntity<AssignmentDto>> action) {
        String redisKey = "idem:" + key;
        boolean owner;
        String existing = null;
        try {
            owner = Boolean.TRUE.equals(
                    redis.opsForValue().setIfAbsent(redisKey, IN_PROGRESS + "|" + fingerprint, INFLIGHT_TTL));
            if (!owner) existing = redis.opsForValue().get(redisKey);
        } catch (RuntimeException e) {
            log.warn("Idempotency store unavailable, executing without dedupe: {}", e.getMessage());
            return action.get();
        }
        if (!owner) {
            if (existing == null) {
                throw new ConflictException("A request with this Idempotency-Key is still being processed");
            }
            if (existing.startsWith(IN_PROGRESS + "|")) {
                requireSameRequest(existing.substring(IN_PROGRESS.length() + 1), fingerprint);
                throw new ConflictException("A request with this Idempotency-Key is still being processed");
            }
            return replay(existing, fingerprint);
        }
        try {
            ResponseEntity<AssignmentDto> response = action.get();
            store(redisKey, response, fingerprint);
            return response;
        } catch (RuntimeException e) {
            release(redisKey);
            throw e;
        }
    }

    private static void requireSameRequest(String storedFingerprint, String fingerprint) {
        if (!storedFingerprint.equals(fingerprint)) {
            throw new UnprocessableException("Idempotency-Key was already used with a different request");
        }
    }

    private void store(String redisKey, ResponseEntity<AssignmentDto> response, String fingerprint) {
        try {
            URI location = response.getHeaders().getLocation();
            Stored stored = new Stored(response.getStatusCode().value(),
                    location == null ? null : location.toString(), mapper.writeValueAsString(response.getBody()), fingerprint);
            redis.opsForValue().set(redisKey, mapper.writeValueAsString(stored), RESULT_TTL);
        } catch (Exception e) {
            log.warn("Could not store idempotent response: {}", e.getMessage());
        }
    }

    private ResponseEntity<AssignmentDto> replay(String raw, String fingerprint) {
        try {
            Stored stored = mapper.readValue(raw, Stored.class);
            requireSameRequest(stored.fingerprint(), fingerprint);
            ResponseEntity.BodyBuilder builder = ResponseEntity.status(stored.status()).header("Idempotent-Replay", "true");
            if (stored.location() != null) builder.location(URI.create(stored.location()));
            return builder.body(mapper.readValue(stored.body(), AssignmentDto.class));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored idempotent response is unreadable", e);
        }
    }

    private void release(String redisKey) {
        try {
            redis.delete(redisKey);
        } catch (RuntimeException e) {
            log.warn("Could not release idempotency key: {}", e.getMessage());
        }
    }
}
