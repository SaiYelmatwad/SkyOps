package com.skyops.service;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;

public record AssignmentRequest(
        @NotNull Long gateId,
        @NotBlank @Size(max = 12) String flightNumber,
        @NotNull Instant startTime,
        @NotNull Instant endTime) {}
