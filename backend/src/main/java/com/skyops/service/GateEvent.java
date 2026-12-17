package com.skyops.service;

/** Pushed to every connected dashboard so it can refresh the affected gate. */
public record GateEvent(String type, Long gateId, Long assignmentId) {}
