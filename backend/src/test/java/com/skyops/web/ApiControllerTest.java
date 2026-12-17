package com.skyops.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.skyops.service.*;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(ApiController.class)
class ApiControllerTest {
    @Autowired MockMvc mvc;
    @MockBean GateAssignmentService assignments;
    @MockBean GateScheduleService schedules;
    @MockBean IdempotencyService idempotency;
    @MockBean EventBroadcaster broadcaster;

    private static final String BODY =
            "{\"gateId\":1,\"flightNumber\":\"SK101\",\"startTime\":\"2026-01-01T10:00:00Z\",\"endTime\":\"2026-01-01T11:00:00Z\"}";
    private static final AssignmentDto DTO = new AssignmentDto(7L, 1L, "SK101",
            Instant.parse("2026-01-01T10:00:00Z"), Instant.parse("2026-01-01T11:00:00Z"), "ON_TIME", 0);

    // ---------- POST /assignments ----------
    @Test
    void post_valid_returns201WithLocation() throws Exception {
        when(assignments.assign(any())).thenReturn(DTO);

        mvc.perform(post("/api/v1/assignments").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/v1/assignments/7"))
                .andExpect(jsonPath("$.flightNumber").value("SK101"));
        verifyNoInteractions(idempotency);
    }

    @Test
    @SuppressWarnings("unchecked")
    void post_withIdempotencyKey_goesThroughIdempotencyService() throws Exception {
        when(idempotency.execute(eq("abc"), anyString(), any())).thenReturn(
                ResponseEntity.created(URI.create("/api/v1/assignments/7")).header("Idempotent-Replay", "true").body(DTO));

        mvc.perform(post("/api/v1/assignments").header("Idempotency-Key", "abc")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replay", "true"));
        verifyNoInteractions(assignments);
    }

    @Test
    void post_sameKeyDifferentPayload_returns422() throws Exception {
        when(idempotency.execute(eq("abc"), anyString(), any()))
                .thenThrow(new UnprocessableException("Idempotency-Key was already used with a different request"));

        mvc.perform(post("/api/v1/assignments").header("Idempotency-Key", "abc")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.detail").value("Idempotency-Key was already used with a different request"));
    }

    @Test
    void post_overlongIdempotencyKey_returns400() throws Exception {
        mvc.perform(post("/api/v1/assignments").header("Idempotency-Key", "k".repeat(129))
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isBadRequest());
    }

    @Test
    void post_conflict_returns409ProblemDetail() throws Exception {
        when(assignments.assign(any())).thenThrow(new ConflictException("Gate is already assigned during that time"));

        mvc.perform(post("/api/v1/assignments").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Gate is already assigned during that time"));
    }

    @Test
    void post_missingFields_returns400() throws Exception {
        mvc.perform(post("/api/v1/assignments").contentType(MediaType.APPLICATION_JSON).content("{\"gateId\":1}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void post_invalidRange_returns400() throws Exception {
        when(assignments.assign(any())).thenThrow(new IllegalArgumentException("endTime must be after startTime"));

        mvc.perform(post("/api/v1/assignments").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isBadRequest());
    }

    // ---------- reads ----------
    @Test
    void getGateSchedule_unknownGate_returns404() throws Exception {
        when(schedules.gateSchedule(eq(99L), anyBoolean())).thenThrow(new NotFoundException("Gate 99 does not exist"));
        mvc.perform(get("/api/v1/gates/99/schedule")).andExpect(status().isNotFound());
    }

    @Test
    void getGateSchedule_exposesCacheHeaders() throws Exception {
        when(schedules.gateSchedule(1L, true)).thenReturn(new CacheResult<>(List.of(DTO), true, 0.42));

        mvc.perform(get("/api/v1/gates/1/schedule"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Cache", "HIT"))
                .andExpect(header().string("X-Query-Time-Ms", "0.42"))
                .andExpect(jsonPath("$[0].status").value("ON_TIME"));
    }

    @Test
    void getFlightSchedule_cacheFalse_bypassesCacheAndReportsMiss() throws Exception {
        Instant from = Instant.parse("2026-01-01T00:00:00Z");
        Instant to = Instant.parse("2026-01-02T00:00:00Z");
        when(schedules.flightSchedule(from, to, false)).thenReturn(new CacheResult<>(List.of(DTO), false, 8.1));

        mvc.perform(get("/api/v1/flights/schedule").param("from", from.toString()).param("to", to.toString())
                        .param("cache", "false"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Cache", "MISS"));
    }

    @Test
    void getFlightSchedule_defaultsToNext24Hours() throws Exception {
        when(schedules.flightSchedule(any(), any(), eq(true))).thenReturn(new CacheResult<>(List.of(), false, 1.0));

        mvc.perform(get("/api/v1/flights/schedule")).andExpect(status().isOk());

        org.mockito.ArgumentCaptor<Instant> from = org.mockito.ArgumentCaptor.forClass(Instant.class);
        org.mockito.ArgumentCaptor<Instant> to = org.mockito.ArgumentCaptor.forClass(Instant.class);
        verify(schedules).flightSchedule(from.capture(), to.capture(), eq(true));
        org.junit.jupiter.api.Assertions.assertEquals(24 * 3600, to.getValue().getEpochSecond() - from.getValue().getEpochSecond());
    }

    @Test
    void getAvailability_returnsStatuses() throws Exception {
        when(schedules.availability(any(), any(), eq(true))).thenReturn(
                new CacheResult<>(List.of(new GateAvailabilityDto(1L, "A1", "A", "OCCUPIED")), false, 2.0));

        mvc.perform(get("/api/v1/gates/availability"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("OCCUPIED"));
    }

    @Test
    void getAvailability_invalidWindow_returns400() throws Exception {
        when(schedules.availability(any(), any(), anyBoolean())).thenThrow(new IllegalArgumentException("end must be after start"));
        mvc.perform(get("/api/v1/gates/availability")).andExpect(status().isBadRequest());
    }

    @Test
    void getGates_returnsList() throws Exception {
        when(schedules.listGates()).thenReturn(List.of(new GateDto(1L, "A1", "A")));
        mvc.perform(get("/api/v1/gates")).andExpect(status().isOk()).andExpect(jsonPath("$[0].code").value("A1"));
    }

    // ---------- delay / cancel ----------
    @Test
    void putDelay_returnsUpdatedAssignment() throws Exception {
        when(assignments.updateDelay(5L, 30)).thenReturn(new AssignmentDto(5L, 1L, "SK101",
                Instant.parse("2026-01-01T10:30:00Z"), Instant.parse("2026-01-01T11:30:00Z"), "DELAYED", 30));

        mvc.perform(put("/api/v1/assignments/5/delay").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"delayMinutes\":30}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DELAYED"))
                .andExpect(jsonPath("$.delayMinutes").value(30));
    }

    @Test
    void putDelay_negative_returns400() throws Exception {
        mvc.perform(put("/api/v1/assignments/5/delay").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"delayMinutes\":-5}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void putDelay_overlap_returns409() throws Exception {
        when(assignments.updateDelay(5L, 30)).thenThrow(new ConflictException("That delay would overlap another flight at this gate"));

        mvc.perform(put("/api/v1/assignments/5/delay").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"delayMinutes\":30}"))
                .andExpect(status().isConflict());
    }

    @Test
    void delete_returns204() throws Exception {
        mvc.perform(delete("/api/v1/assignments/5")).andExpect(status().isNoContent());
        verify(assignments).cancel(5L);
    }
}
