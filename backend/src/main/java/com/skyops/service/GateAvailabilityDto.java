package com.skyops.service;

/** status is AVAILABLE, OCCUPIED (booked in the requested window) or MAINTENANCE. */
public record GateAvailabilityDto(Long id, String code, String terminal, String status) {}
