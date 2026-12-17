package com.skyops.web;

import static org.junit.jupiter.api.Assertions.*;

import com.skyops.AbstractIntegrationTest;
import com.skyops.repo.GateAssignmentRepository;
import com.skyops.service.AssignmentDto;
import com.skyops.service.GateAvailabilityDto;
import com.skyops.service.GateDto;
import com.skyops.service.QueryCache;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;

/** End-to-end over real HTTP against real PostgreSQL + Redis. */
class GateAllocationHttpTest extends AbstractIntegrationTest {
    static final Instant T0 = Instant.parse("2027-06-01T10:00:00Z");
    static final Instant T1 = T0.plus(Duration.ofHours(1));

    @Autowired TestRestTemplate rest;
    @Autowired GateAssignmentRepository repo;
    @Autowired QueryCache queryCache;

    @BeforeEach
    void clean() {
        repo.deleteAll();
        queryCache.invalidateAll();
    }

    private long gateId(String code) {
        return Arrays.stream(Objects.requireNonNull(rest.getForObject("/api/v1/gates", GateDto[].class)))
                .filter(g -> g.code().equals(code)).findFirst().orElseThrow().id();
    }

    private ResponseEntity<String> post(long gateId, String flight, Instant start, Instant end, String idemKey) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (idemKey != null) headers.set("Idempotency-Key", idemKey);
        Map<String, Object> body = Map.of("gateId", gateId, "flightNumber", flight,
                "startTime", start.toString(), "endTime", end.toString());
        return rest.exchange("/api/v1/assignments", HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
    }

    @Test
    void fiftyThreadsBookingTheSameGateAndSlot_exactlyOneGets201_andFortyNineGet409() throws Exception {
        long gate = gateId("A1");
        int threads = 50;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            final int n = i;
            results.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                return post(gate, "SK" + n, T0, T1, UUID.randomUUID().toString()).getStatusCode().value();
            }));
        }
        ready.await();
        go.countDown();

        int created = 0, conflicts = 0;
        for (Future<Integer> f : results) {
            int status = f.get(60, TimeUnit.SECONDS);
            if (status == 201) created++;
            else if (status == 409) conflicts++;
            else fail("Unexpected HTTP status " + status);
        }
        pool.shutdown();

        assertEquals(1, created);
        assertEquals(49, conflicts);
        assertEquals(1, repo.count());
    }

    @Test
    void retryWithSameIdempotencyKey_replaysExactResponseAndCreatesOneRow() throws Exception {
        long gate = gateId("A2");
        String key = UUID.randomUUID().toString();

        ResponseEntity<String> first = post(gate, "SK1", T0, T1, key);
        ResponseEntity<String> retry = post(gate, "SK1", T0, T1, key);

        assertEquals(HttpStatus.CREATED, first.getStatusCode());
        assertEquals(HttpStatus.CREATED, retry.getStatusCode());
        assertEquals(first.getBody(), retry.getBody());
        assertEquals(first.getHeaders().getLocation(), retry.getHeaders().getLocation());
        assertEquals("true", retry.getHeaders().getFirst("Idempotent-Replay"));
        assertNull(first.getHeaders().getFirst("Idempotent-Replay"));
        assertEquals(1, repo.count());
    }

    @Test
    void sameKeyWithDifferentPayload_isRejectedWith422AndCreatesNothingExtra() {
        long gate = gateId("A6");
        String key = UUID.randomUUID().toString();

        assertEquals(HttpStatus.CREATED, post(gate, "SK1", T0, T1, key).getStatusCode());
        ResponseEntity<String> reuse = post(gate, "SK2", T0, T1, key);

        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, reuse.getStatusCode());
        assertEquals(1, repo.count());
    }

    @Test
    void sameSlotWithoutIdempotencyKey_secondRequestIsAConflict() {
        long gate = gateId("A3");
        assertEquals(HttpStatus.CREATED, post(gate, "SK1", T0, T1, null).getStatusCode());
        assertEquals(HttpStatus.CONFLICT, post(gate, "SK2", T0, T1, null).getStatusCode());
    }

    @Test
    void bookingAGateUnderMaintenance_isRejectedWith409() {
        assertEquals(HttpStatus.CONFLICT, post(gateId("B10"), "SK1", T0, T1, null).getStatusCode());
    }

    @Test
    void flightSchedule_missThenHit_andWriteInvalidatesCache() {
        long gate = gateId("A4");
        String url = "/api/v1/flights/schedule?from=" + T0.minus(Duration.ofHours(1)) + "&to=" + T1.plus(Duration.ofHours(1));

        assertEquals("MISS", rest.getForEntity(url, String.class).getHeaders().getFirst("X-Cache"));
        assertEquals("HIT", rest.getForEntity(url, String.class).getHeaders().getFirst("X-Cache"));

        post(gate, "SK1", T0, T1, null);

        ResponseEntity<AssignmentDto[]> afterWrite = rest.getForEntity(url, AssignmentDto[].class);
        assertEquals("MISS", afterWrite.getHeaders().getFirst("X-Cache")); // no stale read
        assertEquals(1, Objects.requireNonNull(afterWrite.getBody()).length);
    }

    @Test
    void availability_reflectsBookingsAndMaintenance() {
        long gate = gateId("A5");
        String url = "/api/v1/gates/availability?start=" + T0 + "&end=" + T1;

        assertEquals("AVAILABLE", statusOf(url, "A5"));
        post(gate, "SK1", T0, T1, null);
        assertEquals("OCCUPIED", statusOf(url, "A5"));
        assertEquals("MAINTENANCE", statusOf(url, "B10"));
    }

    private String statusOf(String url, String code) {
        return Arrays.stream(Objects.requireNonNull(rest.getForObject(url, GateAvailabilityDto[].class)))
                .filter(g -> g.code().equals(code)).findFirst().orElseThrow().status();
    }
}
