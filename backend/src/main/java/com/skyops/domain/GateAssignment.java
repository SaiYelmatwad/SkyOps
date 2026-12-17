package com.skyops.domain;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "gate_assignment")
public class GateAssignment {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private Long gateId;
    private String flightNumber;
    private Instant startTime;
    private Instant endTime;
    @Enumerated(EnumType.STRING)
    private FlightStatus status = FlightStatus.ON_TIME;
    private int delayMinutes;

    protected GateAssignment() {}

    public GateAssignment(Long gateId, String flightNumber, Instant startTime, Instant endTime) {
        this.gateId = gateId;
        this.flightNumber = flightNumber;
        this.startTime = startTime;
        this.endTime = endTime;
    }

    /** Moves the gate slot and records the total delay measured from the original schedule. */
    public void applyDelay(int totalDelayMinutes, Instant newStart, Instant newEnd) {
        this.delayMinutes = totalDelayMinutes;
        this.status = totalDelayMinutes > 0 ? FlightStatus.DELAYED : FlightStatus.ON_TIME;
        this.startTime = newStart;
        this.endTime = newEnd;
    }

    public Long getId() { return id; }
    public Long getGateId() { return gateId; }
    public String getFlightNumber() { return flightNumber; }
    public Instant getStartTime() { return startTime; }
    public Instant getEndTime() { return endTime; }
    public FlightStatus getStatus() { return status; }
    public int getDelayMinutes() { return delayMinutes; }
}
