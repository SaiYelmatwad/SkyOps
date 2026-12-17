package com.skyops.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.skyops.domain.GateAssignment;
import com.skyops.repo.GateAssignmentRepository;
import com.skyops.repo.GateRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

@ExtendWith(MockitoExtension.class)
class GateAssignmentServiceTest {
    private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");
    private static final Instant T1 = T0.plus(Duration.ofHours(1));

    @Mock GateRepository gates;
    @Mock GateAssignmentRepository assignments;
    @Mock GateLock lock;
    @Mock QueryCache cache;
    @Mock EventBroadcaster events;
    @InjectMocks GateAssignmentService service;

    private AssignmentRequest request() { return new AssignmentRequest(1L, "SK101", T0, T1); }

    private void gateExistsAndLockGranted() {
        when(gates.existsById(1L)).thenReturn(true);
        when(lock.acquire(eq(1L), any())).thenReturn(Optional.of("tok"));
    }

    // ---------- assign ----------
    @Test
    void assign_savesEvictsCachePublishesEventAndReleasesLock() {
        gateExistsAndLockGranted();
        when(assignments.existsByGateIdAndStartTimeLessThanAndEndTimeGreaterThan(1L, T1, T0)).thenReturn(false);
        when(assignments.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));

        AssignmentDto dto = service.assign(request());

        assertEquals("SK101", dto.flightNumber());
        assertEquals("ON_TIME", dto.status());
        verify(cache).invalidateAll();
        verify(events).publish(new GateEvent("ASSIGNED", 1L, null));
        verify(lock).release(1L, "tok");
    }

    @Test
    void assign_overlap_throwsConflictAndStillReleasesLock() {
        gateExistsAndLockGranted();
        when(assignments.existsByGateIdAndStartTimeLessThanAndEndTimeGreaterThan(1L, T1, T0)).thenReturn(true);

        assertThrows(ConflictException.class, () -> service.assign(request()));

        verify(assignments, never()).saveAndFlush(any());
        verify(cache, never()).invalidateAll();
        verifyNoInteractions(events);
        verify(lock).release(1L, "tok");
    }

    @Test
    void assign_databaseConstraintViolation_becomesConflict() {
        gateExistsAndLockGranted();
        when(assignments.existsByGateIdAndStartTimeLessThanAndEndTimeGreaterThan(1L, T1, T0)).thenReturn(false);
        when(assignments.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("no_gate_overlap"));

        assertThrows(ConflictException.class, () -> service.assign(request()));

        verify(cache, never()).invalidateAll();
        verifyNoInteractions(events);
        verify(lock).release(1L, "tok");
    }

    @Test
    void assign_gateUnderMaintenance_throwsConflictWithoutLocking() {
        when(gates.existsById(1L)).thenReturn(true);
        when(gates.existsByIdAndStatus(1L, com.skyops.domain.GateStatus.MAINTENANCE)).thenReturn(true);

        assertThrows(ConflictException.class, () -> service.assign(request()));

        verifyNoInteractions(lock);
    }

    @Test
    void assign_unknownGate_throwsNotFoundWithoutLocking() {
        when(gates.existsById(1L)).thenReturn(false);
        assertThrows(NotFoundException.class, () -> service.assign(request()));
        verifyNoInteractions(lock);
    }

    @Test
    void assign_endBeforeStart_throwsIllegalArgument() {
        AssignmentRequest bad = new AssignmentRequest(1L, "SK101", T1, T0);
        assertThrows(IllegalArgumentException.class, () -> service.assign(bad));
        verifyNoInteractions(gates, lock);
    }

    @Test
    void assign_lockTimeout_throwsConflictAndNeverReleases() {
        when(gates.existsById(1L)).thenReturn(true);
        when(lock.acquire(eq(1L), any())).thenReturn(Optional.empty());

        assertThrows(ConflictException.class, () -> service.assign(request()));

        verify(lock, never()).release(anyLong(), anyString());
        verifyNoInteractions(assignments);
    }

    // ---------- delay ----------
    @Test
    void updateDelay_shiftsSlotMarksDelayedAndNotifies() {
        GateAssignment a = new GateAssignment(1L, "SK101", T0, T1);
        when(assignments.findById(5L)).thenReturn(Optional.of(a));
        when(lock.acquire(eq(1L), any())).thenReturn(Optional.of("tok"));
        when(assignments.existsByGateIdAndIdNotAndStartTimeLessThanAndEndTimeGreaterThan(
                1L, 5L, T1.plus(Duration.ofMinutes(30)), T0.plus(Duration.ofMinutes(30)))).thenReturn(false);
        when(assignments.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));

        AssignmentDto dto = service.updateDelay(5L, 30);

        assertEquals("DELAYED", dto.status());
        assertEquals(30, dto.delayMinutes());
        assertEquals(T0.plus(Duration.ofMinutes(30)), dto.startTime());
        assertEquals(T1.plus(Duration.ofMinutes(30)), dto.endTime());
        verify(cache).invalidateAll();
        verify(events).publish(new GateEvent("DELAYED", 1L, null));
        verify(lock).release(1L, "tok");
    }

    @Test
    void updateDelay_clearingDelayRestoresOnTimeAndOriginalSlot() {
        GateAssignment a = new GateAssignment(1L, "SK101", T0, T1);
        a.applyDelay(30, T0.plus(Duration.ofMinutes(30)), T1.plus(Duration.ofMinutes(30)));
        when(assignments.findById(5L)).thenReturn(Optional.of(a));
        when(lock.acquire(eq(1L), any())).thenReturn(Optional.of("tok"));
        when(assignments.existsByGateIdAndIdNotAndStartTimeLessThanAndEndTimeGreaterThan(1L, 5L, T1, T0)).thenReturn(false);
        when(assignments.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));

        AssignmentDto dto = service.updateDelay(5L, 0);

        assertEquals("ON_TIME", dto.status());
        assertEquals(T0, dto.startTime());
    }

    @Test
    void updateDelay_overlappingNextFlight_throwsConflictAndChangesNothing() {
        GateAssignment a = new GateAssignment(1L, "SK101", T0, T1);
        when(assignments.findById(5L)).thenReturn(Optional.of(a));
        when(lock.acquire(eq(1L), any())).thenReturn(Optional.of("tok"));
        when(assignments.existsByGateIdAndIdNotAndStartTimeLessThanAndEndTimeGreaterThan(
                eq(1L), eq(5L), any(), any())).thenReturn(true);

        assertThrows(ConflictException.class, () -> service.updateDelay(5L, 30));

        verify(assignments, never()).saveAndFlush(any());
        verifyNoInteractions(events);
        verify(lock).release(1L, "tok");
        assertEquals(0, a.getDelayMinutes());
    }

    @Test
    void updateDelay_databaseConstraintViolation_becomesConflict() {
        GateAssignment a = new GateAssignment(1L, "SK101", T0, T1);
        when(assignments.findById(5L)).thenReturn(Optional.of(a));
        when(lock.acquire(eq(1L), any())).thenReturn(Optional.of("tok"));
        when(assignments.existsByGateIdAndIdNotAndStartTimeLessThanAndEndTimeGreaterThan(
                eq(1L), eq(5L), any(), any())).thenReturn(false);
        when(assignments.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("no_gate_overlap"));

        assertThrows(ConflictException.class, () -> service.updateDelay(5L, 30));
        verify(lock).release(1L, "tok");
    }

    @Test
    void updateDelay_lockTimeout_throwsConflict() {
        when(assignments.findById(5L)).thenReturn(Optional.of(new GateAssignment(1L, "SK101", T0, T1)));
        when(lock.acquire(eq(1L), any())).thenReturn(Optional.empty());

        assertThrows(ConflictException.class, () -> service.updateDelay(5L, 30));
        verify(lock, never()).release(anyLong(), anyString());
    }

    @Test
    void updateDelay_outOfRange_throwsIllegalArgument() {
        assertThrows(IllegalArgumentException.class, () -> service.updateDelay(5L, -1));
        assertThrows(IllegalArgumentException.class, () -> service.updateDelay(5L, 1441));
        verifyNoInteractions(assignments, lock);
    }

    @Test
    void updateDelay_unknownAssignment_throwsNotFound() {
        when(assignments.findById(5L)).thenReturn(Optional.empty());
        assertThrows(NotFoundException.class, () -> service.updateDelay(5L, 10));
    }

    // ---------- cancel ----------
    @Test
    void cancel_deletesEvictsCacheAndNotifies() {
        GateAssignment a = new GateAssignment(1L, "SK101", T0, T1);
        when(assignments.findById(5L)).thenReturn(Optional.of(a));

        service.cancel(5L);

        verify(assignments).delete(a);
        verify(cache).invalidateAll();
        verify(events).publish(new GateEvent("CANCELLED", 1L, null));
    }

    @Test
    void cancel_missing_throwsNotFound() {
        when(assignments.findById(5L)).thenReturn(Optional.empty());
        assertThrows(NotFoundException.class, () -> service.cancel(5L));
    }
}
