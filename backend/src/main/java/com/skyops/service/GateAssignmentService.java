package com.skyops.service;

import com.skyops.domain.GateAssignment;
import com.skyops.domain.GateStatus;
import com.skyops.repo.GateAssignmentRepository;
import com.skyops.repo.GateRepository;
import java.time.Duration;
import java.time.Instant;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

/**
 * Three layers against double booking:
 *  1. Redis per-gate lock (serialises writers across instances, cheap fast path)
 *  2. Overlap check inside the lock (clean 409 message)
 *  3. PostgreSQL EXCLUDE constraint (guarantee even if 1 and 2 are bypassed or Redis is down)
 * Every successful change evicts the cache and pushes an event to live dashboards.
 */
@Service
public class GateAssignmentService {
    private static final Duration LOCK_WAIT = Duration.ofSeconds(3);
    private static final String BUSY = "Gate is busy, retry shortly";
    private static final String OVERLAP = "Gate is already assigned during that time";

    private final GateRepository gates;
    private final GateAssignmentRepository assignments;
    private final GateLock lock;
    private final QueryCache cache;
    private final EventBroadcaster events;

    public GateAssignmentService(GateRepository gates, GateAssignmentRepository assignments,
                                 GateLock lock, QueryCache cache, EventBroadcaster events) {
        this.gates = gates;
        this.assignments = assignments;
        this.lock = lock;
        this.cache = cache;
        this.events = events;
    }

    public AssignmentDto assign(AssignmentRequest r) {
        if (!r.endTime().isAfter(r.startTime())) {
            throw new IllegalArgumentException("endTime must be after startTime");
        }
        if (!gates.existsById(r.gateId())) {
            throw new NotFoundException("Gate " + r.gateId() + " does not exist");
        }
        if (gates.existsByIdAndStatus(r.gateId(), GateStatus.MAINTENANCE)) {
            throw new ConflictException("Gate is under maintenance");
        }
        String token = lock.acquire(r.gateId(), LOCK_WAIT).orElseThrow(() -> new ConflictException(BUSY));
        try {
            if (assignments.existsByGateIdAndStartTimeLessThanAndEndTimeGreaterThan(
                    r.gateId(), r.endTime(), r.startTime())) {
                throw new ConflictException(OVERLAP);
            }
            GateAssignment saved = assignments.saveAndFlush(
                    new GateAssignment(r.gateId(), r.flightNumber(), r.startTime(), r.endTime()));
            changed("ASSIGNED", saved);
            return AssignmentDto.from(saved);
        } catch (DataIntegrityViolationException e) {
            throw new ConflictException(OVERLAP);
        } finally {
            lock.release(r.gateId(), token);
        }
    }

    /**
     * Sets the total delay for a flight. The gate slot shifts by the difference, and the shift is
     * rejected with a conflict if it would collide with another flight at the same gate.
     */
    public AssignmentDto updateDelay(Long assignmentId, int delayMinutes) {
        if (delayMinutes < 0 || delayMinutes > 1440) {
            throw new IllegalArgumentException("delayMinutes must be between 0 and 1440");
        }
        Long gateId = find(assignmentId).getGateId();
        String token = lock.acquire(gateId, LOCK_WAIT).orElseThrow(() -> new ConflictException(BUSY));
        try {
            GateAssignment a = find(assignmentId); // re-read inside the lock
            long shift = delayMinutes - a.getDelayMinutes();
            Instant newStart = a.getStartTime().plus(Duration.ofMinutes(shift));
            Instant newEnd = a.getEndTime().plus(Duration.ofMinutes(shift));
            if (shift != 0 && assignments.existsByGateIdAndIdNotAndStartTimeLessThanAndEndTimeGreaterThan(
                    gateId, assignmentId, newEnd, newStart)) {
                throw new ConflictException("That delay would overlap another flight at this gate");
            }
            a.applyDelay(delayMinutes, newStart, newEnd);
            GateAssignment saved = assignments.saveAndFlush(a);
            changed("DELAYED", saved);
            return AssignmentDto.from(saved);
        } catch (DataIntegrityViolationException e) {
            throw new ConflictException("That delay would overlap another flight at this gate");
        } finally {
            lock.release(gateId, token);
        }
    }

    public void cancel(Long assignmentId) {
        GateAssignment a = find(assignmentId);
        assignments.delete(a);
        changed("CANCELLED", a);
    }

    private GateAssignment find(Long id) {
        return assignments.findById(id)
                .orElseThrow(() -> new NotFoundException("Assignment " + id + " does not exist"));
    }

    /** Called only after the database change is committed, so readers reload fresh data. */
    private void changed(String type, GateAssignment a) {
        cache.invalidateAll();
        events.publish(new GateEvent(type, a.getGateId(), a.getId()));
    }
}
