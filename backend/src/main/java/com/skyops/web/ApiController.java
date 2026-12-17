package com.skyops.web;

import com.skyops.service.*;
import jakarta.validation.Valid;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/v1")
public class ApiController {
    private static final int MAX_KEY_LENGTH = 128;

    private final GateAssignmentService assignmentService;
    private final GateScheduleService scheduleService;
    private final IdempotencyService idempotency;
    private final EventBroadcaster broadcaster;

    public ApiController(GateAssignmentService assignmentService, GateScheduleService scheduleService,
                         IdempotencyService idempotency, EventBroadcaster broadcaster) {
        this.assignmentService = assignmentService;
        this.scheduleService = scheduleService;
        this.idempotency = idempotency;
        this.broadcaster = broadcaster;
    }

    @GetMapping("/gates")
    public List<GateDto> gates() { return scheduleService.listGates(); }

    /** Which gates are free, occupied or in maintenance for a time window (default: next 2 hours). */
    @GetMapping("/gates/availability")
    public ResponseEntity<List<GateAvailabilityDto>> availability(
            @RequestParam(required = false) Instant start, @RequestParam(required = false) Instant end,
            @RequestParam(defaultValue = "true") boolean cache) {
        Instant from = start != null ? start : now();
        Instant to = end != null ? end : from.plus(Duration.ofHours(2));
        return timed(scheduleService.availability(from, to, cache));
    }

    @GetMapping("/gates/{id}/schedule")
    public ResponseEntity<List<AssignmentDto>> gateSchedule(@PathVariable Long id,
                                                            @RequestParam(defaultValue = "true") boolean cache) {
        return timed(scheduleService.gateSchedule(id, cache));
    }

    /** Every allocation across all gates in a window (default: next 24 hours). */
    @GetMapping("/flights/schedule")
    public ResponseEntity<List<AssignmentDto>> flightSchedule(
            @RequestParam(required = false) Instant from, @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "true") boolean cache) {
        Instant start = from != null ? from : now();
        Instant end = to != null ? to : start.plus(Duration.ofHours(24));
        return timed(scheduleService.flightSchedule(start, end, cache));
    }

    @PostMapping("/assignments")
    public ResponseEntity<AssignmentDto> assign(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody AssignmentRequest request) {
        Supplier<ResponseEntity<AssignmentDto>> action = () -> {
            AssignmentDto created = assignmentService.assign(request);
            return ResponseEntity.created(URI.create("/api/v1/assignments/" + created.id())).body(created);
        };
        if (idempotencyKey == null || idempotencyKey.isBlank()) return action.get();
        if (idempotencyKey.length() > MAX_KEY_LENGTH) {
            throw new IllegalArgumentException("Idempotency-Key must be at most " + MAX_KEY_LENGTH + " characters");
        }
        return idempotency.execute(idempotencyKey.trim(), IdempotencyService.fingerprint(request), action);
    }

    @PutMapping("/assignments/{id}/delay")
    public AssignmentDto delay(@PathVariable Long id, @Valid @RequestBody DelayRequest request) {
        return assignmentService.updateDelay(id, request.delayMinutes());
    }

    @DeleteMapping("/assignments/{id}")
    public ResponseEntity<Void> cancel(@PathVariable Long id) {
        assignmentService.cancel(id);
        return ResponseEntity.noContent().build();
    }

    /** Live stream of gate changes (Server-Sent Events). */
    @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events() { return broadcaster.subscribe(); }

    // Truncated to the minute so default windows produce identical cache keys within that minute.
    private static Instant now() { return Instant.now().truncatedTo(ChronoUnit.MINUTES); }

    private static <T> ResponseEntity<T> timed(CacheResult<T> result) {
        return ResponseEntity.ok()
                .header("X-Cache", result.hit() ? "HIT" : "MISS")
                .header("X-Query-Time-Ms", String.format(Locale.ROOT, "%.2f", result.millis()))
                .body(result.value());
    }
}
