package com.skyops.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.skyops.domain.Gate;
import com.skyops.domain.GateStatus;
import com.skyops.repo.GateAssignmentRepository;
import com.skyops.repo.GateRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;

/** Read side. Every method is cache-aside through {@link QueryCache}; useCache=false forces a DB read. */
@Service
public class GateScheduleService {
    static final Duration SCHEDULE_TTL = Duration.ofSeconds(60);
    static final Duration AVAILABILITY_TTL = Duration.ofSeconds(30);
    private static final TypeReference<List<AssignmentDto>> SCHEDULE_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<GateAvailabilityDto>> AVAILABILITY_TYPE = new TypeReference<>() {};

    private final GateRepository gates;
    private final GateAssignmentRepository assignments;
    private final QueryCache cache;
    private final MeterRegistry meters;

    public GateScheduleService(GateRepository gates, GateAssignmentRepository assignments,
                               QueryCache cache, MeterRegistry meters) {
        this.gates = gates;
        this.assignments = assignments;
        this.cache = cache;
        this.meters = meters;
    }

    public List<GateDto> listGates() {
        return gates.findAll().stream().map(g -> new GateDto(g.getId(), g.getCode(), g.getTerminal())).toList();
    }

    public CacheResult<List<AssignmentDto>> gateSchedule(Long gateId, boolean useCache) {
        return count(cache.get("gate-schedule", String.valueOf(gateId), SCHEDULE_TTL, SCHEDULE_TYPE, () -> {
            if (!gates.existsById(gateId)) {
                throw new NotFoundException("Gate " + gateId + " does not exist");
            }
            return assignments.findByGateIdOrderByStartTime(gateId).stream().map(AssignmentDto::from).toList();
        }, useCache));
    }

    public CacheResult<List<AssignmentDto>> flightSchedule(Instant from, Instant to, boolean useCache) {
        requireWindow(from, to);
        return count(cache.get("flight-schedule", from + "|" + to, SCHEDULE_TTL, SCHEDULE_TYPE,
                () -> assignments.findByStartTimeLessThanAndEndTimeGreaterThanOrderByStartTime(to, from)
                        .stream().map(AssignmentDto::from).toList(), useCache));
    }

    public CacheResult<List<GateAvailabilityDto>> availability(Instant start, Instant end, boolean useCache) {
        requireWindow(start, end);
        return count(cache.get("availability", start + "|" + end, AVAILABILITY_TTL, AVAILABILITY_TYPE, () -> {
            Set<Long> busy = assignments.findBusyGateIds(start, end);
            return gates.findAll().stream().map(g -> new GateAvailabilityDto(
                    g.getId(), g.getCode(), g.getTerminal(), statusOf(g, busy))).toList();
        }, useCache));
    }

    private static String statusOf(Gate gate, Set<Long> busy) {
        if (gate.getStatus() == GateStatus.MAINTENANCE) return "MAINTENANCE";
        return busy.contains(gate.getId()) ? "OCCUPIED" : "AVAILABLE";
    }

    private static void requireWindow(Instant from, Instant to) {
        if (!to.isAfter(from)) throw new IllegalArgumentException("end must be after start");
    }

    private <T> CacheResult<T> count(CacheResult<T> result) {
        meters.counter(result.hit() ? "skyops.cache.hit" : "skyops.cache.miss").increment();
        return result;
    }
}
