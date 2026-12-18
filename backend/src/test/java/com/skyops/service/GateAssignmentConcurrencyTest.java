package com.skyops.service;

import static org.junit.jupiter.api.Assertions.*;

import com.skyops.AbstractIntegrationTest;
import com.skyops.domain.GateAssignment;
import com.skyops.repo.GateAssignmentRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

/** Real PostgreSQL + Redis via Testcontainers (needs Docker). */
class GateAssignmentConcurrencyTest extends AbstractIntegrationTest {
    static final Instant T0 = Instant.parse("2026-03-01T10:00:00Z");

    @Autowired GateAssignmentService service;
    @Autowired GateScheduleService schedules;
    @Autowired GateAssignmentRepository repo;
    @Autowired QueryCache queryCache;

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
            final int n = i;
            futures.add(pool.submit(() -> service.assign(new AssignmentRequest(
                    2L, "SK" + n, T0.plus(Duration.ofHours(n)), T0.plus(Duration.ofHours(n + 1))))));
        }
        for (Future<AssignmentDto> f : futures) assertNotNull(f.get(30, TimeUnit.SECONDS));
        pool.shutdown();

        assertEquals(slots, repo.count());
    }

    @Test
    void databaseConstraintAloneRejectsOverlap_evenWhenServiceIsBypassed() {
        repo.saveAndFlush(new GateAssignment(3L, "SK1", T0, T0.plus(Duration.ofHours(2))));

        assertThrows(DataIntegrityViolationException.class, () ->
                repo.saveAndFlush(new GateAssignment(3L, "SK2", T0.plus(Duration.ofHours(1)), T0.plus(Duration.ofHours(3)))));
    }

    @Test
    void backToBackSlotsAreAllowed() {
        service.assign(new AssignmentRequest(4L, "SK1", T0, T0.plus(Duration.ofHours(1))));
        assertDoesNotThrow(() -> service.assign(
                new AssignmentRequest(4L, "SK2", T0.plus(Duration.ofHours(1)), T0.plus(Duration.ofHours(2)))));
    }

    @Test
    void cacheIsInvalidatedAfterWriteAndCancel() {
        assertTrue(schedules.gateSchedule(5L, true).value().isEmpty());            // miss, caches []
        AssignmentDto created = service.assign(new AssignmentRequest(5L, "SK1", T0, T0.plus(Duration.ofHours(1))));
        assertEquals(1, schedules.gateSchedule(5L, true).value().size());          // invalidated, reloaded
        service.cancel(created.id());
        assertTrue(schedules.gateSchedule(5L, true).value().isEmpty());
    }

    @Test
    void delayShiftsSlotAndShowsInScheduleThenClears() {
        AssignmentDto a = service.assign(new AssignmentRequest(6L, "SK1", T0, T0.plus(Duration.ofHours(1))));

        AssignmentDto delayed = service.updateDelay(a.id(), 30);
        assertEquals("DELAYED", delayed.status());
        assertEquals(T0.plus(Duration.ofMinutes(30)), delayed.startTime());
        assertEquals("DELAYED", schedules.gateSchedule(6L, true).value().get(0).status());

        AssignmentDto cleared = service.updateDelay(a.id(), 0);
        assertEquals("ON_TIME", cleared.status());
        assertEquals(T0, cleared.startTime());
    }

    @Test
    void delayThatCollidesWithNextFlightIsRejectedAndSlotUnchanged() {
        AssignmentDto first = service.assign(new AssignmentRequest(7L, "SK1", T0, T0.plus(Duration.ofHours(1))));
        service.assign(new AssignmentRequest(7L, "SK2", T0.plus(Duration.ofHours(1)), T0.plus(Duration.ofHours(2))));

        assertThrows(ConflictException.class, () -> service.updateDelay(first.id(), 30));

        GateAssignment unchanged = repo.findById(first.id()).orElseThrow();
        assertEquals(T0, unchanged.getStartTime());
        assertEquals(0, unchanged.getDelayMinutes());
        assertEquals(2, repo.count());                                              // nothing added or removed
        assertEquals(2, repo.findByGateIdOrderByStartTime(7L).size());
        assertTrue(repo.findBusyGateIds(T0, T0.plus(Duration.ofHours(2))).contains(7L));
    }
}
