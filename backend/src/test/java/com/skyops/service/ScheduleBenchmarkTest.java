package com.skyops.service;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.skyops.AbstractIntegrationTest;
import com.skyops.domain.GateAssignment;
import com.skyops.repo.GateAssignmentRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Benchmark logger: P50/P99 of the flight schedule lookup, Redis-cached vs straight from PostgreSQL.
 * Results are logged and written to target/benchmark-latency.txt. It asserts nothing about which is
 * faster: the numbers depend on the machine, so report what you measure.
 */
class ScheduleBenchmarkTest extends AbstractIntegrationTest {
    private static final Logger log = LoggerFactory.getLogger(ScheduleBenchmarkTest.class);
    private static final int WARMUP = 200;
    private static final int SAMPLES = 2000;

    @Autowired GateScheduleService schedules;
    @Autowired GateAssignmentRepository repo;
    @Autowired QueryCache queryCache;

    @Test
    void cachedVersusUncachedScheduleLookup() throws Exception {
        repo.deleteAll();
        Instant from = Instant.parse("2027-09-01T00:00:00Z");
        Instant to = from.plus(Duration.ofDays(2));
        List<GateDto> gates = schedules.listGates();
        List<GateAssignment> rows = new ArrayList<>();
        for (int g = 0; g < 10; g++) {
            for (int slot = 0; slot < 30; slot++) {
                rows.add(new GateAssignment(gates.get(g).id(), "BM" + g + "-" + slot,
                        from.plus(Duration.ofHours(slot)), from.plus(Duration.ofHours(slot + 1))));
            }
        }
        repo.saveAll(rows); // 300 allocations across 10 gates
        queryCache.invalidateAll();

        double[] cached = measure(() -> schedules.flightSchedule(from, to, true));
        double[] uncached = measure(() -> schedules.flightSchedule(from, to, false));

        String report = String.format(Locale.ROOT,
                "Flight schedule lookup, 300 rows, %d samples each (client-side, ms)%n"
                        + "  Redis cache : P50 = %.2f  P99 = %.2f%n"
                        + "  PostgreSQL  : P50 = %.2f  P99 = %.2f%n",
                SAMPLES, percentile(cached, 50), percentile(cached, 99),
                percentile(uncached, 50), percentile(uncached, 99));
        log.info("\n{}", report);
        Files.createDirectories(Path.of("target"));
        Files.writeString(Path.of("target", "benchmark-latency.txt"), report);

        assertTrue(percentile(cached, 99) > 0 && percentile(uncached, 99) > 0);
    }

    private static double[] measure(Supplier<CacheResult<List<AssignmentDto>>> call) {
        for (int i = 0; i < WARMUP; i++) call.get();
        double[] samples = new double[SAMPLES];
        for (int i = 0; i < SAMPLES; i++) {
            long start = System.nanoTime();
            call.get();
            samples[i] = (System.nanoTime() - start) / 1_000_000.0;
        }
        return samples;
    }

    static double percentile(double[] samples, double p) {
        double[] sorted = samples.clone();
        Arrays.sort(sorted);
        int index = (int) Math.ceil(p / 100.0 * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(index, sorted.length - 1))];
    }
}
