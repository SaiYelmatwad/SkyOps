package com.skyops.service;

/** A value plus how it was obtained: served from Redis (hit) or loaded from PostgreSQL, and how long it took. */
public record CacheResult<T>(T value, boolean hit, double millis) {}
