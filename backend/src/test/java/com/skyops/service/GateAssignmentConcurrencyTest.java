package com.skyops.service;

import static org.junit.jupiter.api.Assertions.*;

import com.skyops.AbstractIntegrationTest;
import com.skyops.domain.GateAssignment;
import com.skyops.repo.GateAssignmentRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Real PostgreSQL + Redis via Testcontainers (needs Docker). */
class GateAssignmentConcurrencyTest extends AbstractIntegrationTest {
    @Autowired GateAssignmentService service;
    @Autowired GateScheduleService schedules;
    @Autowired GateAssignmentRepository repo;
    @Autowired QueryCache queryCache;

    static final Instant T0 = Instant.parse("2026-03-01T10:00:00Z");

    @BeforeEach
    void clean() {
        repo.deleteAll();
        queryCache.invalidateAll();
    }

    @Test
    void hundredThreadsSameGateSameSlot_exactlyOneWins() throws Exception {
        int threads = 100;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger ok = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            final int n = i;
            futures.add(pool.submit(() -> {
                ready.countDown();
                try {
                    go.await();
                    service.assign(new AssignmentRequest(1L, "SK" + n, T0, T0.plus(Duration.ofHours(1))));
                    ok.incrementAndGet();
                } catch (ConflictException e) {
                    conflicts.incrementAndGet();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
        }
        ready.await();
        go.countDown();
        for (Future<?> f : futures) f.get(30, TimeUnit.SECONDS);
        pool.shutdown();

        assertEquals(1, ok.get());
        assertEquals(threads - 1, conflicts.get());
        assertEquals(1, repo.count());
    }

    @Test
    void nonOverlappingSlotsOnSameGate_allSucceedConcurrently() throws Exception {
        int slots = 40;
        ExecutorService pool = Executors.newFixedThreadPool(slots);
        List<Future<AssignmentDto>> futures = new ArrayList<>();
        for (int i = 0; i < slots; i++) {
            final int slot = i;
            futures.add(pool.submit(() -> service.assign(new AssignmentRequest(
                    1L, "SLOT" + slot, T0.plus(Duration.ofHours(slot * 2L)), T0.plus(Duration.ofHours(slot * 2L + 1))))));
        }
        pool.shutdown();
        for (Future<AssignmentDto> f : futures) {
            assertNotNull(f.get(30, TimeUnit.SECONDS).id());
        }
        assertEquals(slots, repo.count());

        List<GateAssignment> all = repo.findAll();
        assertEquals(slots, all.size());
        GateAvailabilityDto avail = service.availability(1L, T0, T0.plus(Duration.ofHours(slots * 2L)));
        assertEquals(slots, avail.assignments().size());
    }
}
