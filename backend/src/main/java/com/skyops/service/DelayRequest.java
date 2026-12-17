package com.skyops.service;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** Total delay in minutes from the ORIGINAL schedule (0 clears the delay). */
public record DelayRequest(@NotNull @Min(0) @Max(1440) Integer delayMinutes) {}
