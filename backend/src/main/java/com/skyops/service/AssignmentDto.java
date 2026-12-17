package com.skyops.service;

import com.skyops.domain.GateAssignment;
import java.time.Instant;

public record AssignmentDto(Long id, Long gateId, String flightNumber, Instant startTime, Instant endTime,
                            String status, int delayMinutes) {
    public static AssignmentDto from(GateAssignment a) {
        return new AssignmentDto(a.getId(), a.getGateId(), a.getFlightNumber(), a.getStartTime(), a.getEndTime(),
                a.getStatus().name(), a.getDelayMinutes());
    }
}
