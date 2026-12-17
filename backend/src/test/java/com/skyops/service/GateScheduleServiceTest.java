package com.skyops.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.skyops.domain.Gate;
import com.skyops.domain.GateAssignment;
import com.skyops.domain.GateStatus;
import com.skyops.repo.GateAssignmentRepository;
import com.skyops.repo.GateRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.reflect.Constructor;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class GateScheduleServiceTest {
    private static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-01-02T00:00:00Z");

    @Mock GateRepository gates;
    @Mock GateAssignmentRepository assignments;
    @Mock QueryCache cache;
    SimpleMeterRegistry meters = new SimpleMeterRegistry();
    GateScheduleService service;

    @BeforeEach
    void setUp() { service = new GateScheduleService(gates, assignments, cache, meters); }

    /** Makes the mocked cache behave like a permanent miss: run the loader. */
    @SuppressWarnings("unchecked")
    private void cacheMisses() {
        lenient().doAnswer(inv -> new CacheResult<>(((Supplier<Object>) inv.getArgument(4)).get(), false, 1.5))
                .when(cache).get(anyString(), anyString(), any(), any(), any(), anyBoolean());
    }

    private static Gate gate(long id, String code, GateStatus status) {
        try {
            Constructor<Gate> ctor = Gate.class.getDeclaredConstructor();
            ctor.setAccessible(true);
            Gate g = ctor.newInstance();
            ReflectionTestUtils.setField(g, "id", id);
            ReflectionTestUtils.setField(g, "code", code);
            ReflectionTestUtils.setField(g, "terminal", "A");
            ReflectionTestUtils.setField(g, "status", status);
            return g;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Failed to instantiate Gate for test", e);
        }
    }

    @Test
    void gateSchedule_cacheHit_countsHitAndSkipsDatabase() {
        List<AssignmentDto> cached = List.of(new AssignmentDto(1L, 1L, "SK1", FROM, TO, "ON_TIME", 0));
        when(cache.get(eq("gate-schedule"), eq("1"), any(), any(), any(), eq(true)))
                .thenReturn(new CacheResult<>(cached, true, 0.4));

        CacheResult<List<AssignmentDto>> r = service.gateSchedule(1L, true);

        assertTrue(r.hit());
        assertEquals(cached, r.value());
        verifyNoInteractions(assignments, gates);
        assertEquals(1.0, meters.counter("skyops.cache.hit").count());
    }

    @Test
    void gateSchedule_miss_loadsFromRepositoryAndCountsMiss() {
        cacheMisses();
        when(gates.existsById(1L)).thenReturn(true);
        when(assignments.findByGateIdOrderByStartTime(1L)).thenReturn(List.of(new GateAssignment(1L, "SK1", FROM, TO)));

        CacheResult<List<AssignmentDto>> r = service.gateSchedule(1L, true);

        assertEquals(1, r.value().size());
        assertEquals("SK1", r.value().get(0).flightNumber());
        assertEquals(1.0, meters.counter("skyops.cache.miss").count());
    }

    @Test
    void gateSchedule_unknownGate_throwsNotFound() {
        cacheMisses();
        when(gates.existsById(9L)).thenReturn(false);
        assertThrows(NotFoundException.class, () -> service.gateSchedule(9L, true));
    }

    @Test
    void flightSchedule_loadsAllGatesInWindow() {
        cacheMisses();
        when(assignments.findByStartTimeLessThanAndEndTimeGreaterThanOrderByStartTime(TO, FROM))
                .thenReturn(List.of(new GateAssignment(1L, "SK1", FROM, TO), new GateAssignment(2L, "SK2", FROM, TO)));

        assertEquals(2, service.flightSchedule(FROM, TO, true).value().size());
    }

    @Test
    void flightSchedule_invalidWindow_throwsIllegalArgument() {
        assertThrows(IllegalArgumentException.class, () -> service.flightSchedule(TO, FROM, true));
        verifyNoInteractions(cache);
    }

    @Test
    void availability_classifiesGatesAsAvailableOccupiedOrMaintenance() {
        cacheMisses();
        when(gates.findAll()).thenReturn(List.of(
                gate(1, "A1", GateStatus.ACTIVE), gate(2, "A2", GateStatus.ACTIVE), gate(3, "B10", GateStatus.MAINTENANCE)));
        when(assignments.findBusyGateIds(FROM, TO)).thenReturn(Set.of(1L, 3L)); // maintenance wins over busy

        List<GateAvailabilityDto> result = service.availability(FROM, TO, true).value();

        assertEquals("OCCUPIED", result.get(0).status());
        assertEquals("AVAILABLE", result.get(1).status());
        assertEquals("MAINTENANCE", result.get(2).status());
    }

    @Test
    void availability_invalidWindow_throwsIllegalArgument() {
        assertThrows(IllegalArgumentException.class, () -> service.availability(TO, TO, true));
    }

    @Test
    void listGates_mapsEntities() {
        when(gates.findAll()).thenReturn(List.of(gate(1, "A1", GateStatus.ACTIVE)));
        assertEquals(new GateDto(1L, "A1", "A"), service.listGates().get(0));
    }
}
