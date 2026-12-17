package com.skyops.repo;

import com.skyops.domain.GateAssignment;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GateAssignmentRepository extends JpaRepository<GateAssignment, Long> {

    List<GateAssignment> findByGateIdOrderByStartTime(Long gateId);

    /** All allocations (any gate) overlapping [from, to), ordered for the schedule board. */
    List<GateAssignment> findByStartTimeLessThanAndEndTimeGreaterThanOrderByStartTime(Instant to, Instant from);

    /** Half-open overlap test: existing.start < newEnd AND existing.end > newStart. */
    boolean existsByGateIdAndStartTimeLessThanAndEndTimeGreaterThan(Long gateId, Instant newEnd, Instant newStart);

    /** Same test, ignoring one assignment (used when that assignment itself is being moved). */
    boolean existsByGateIdAndIdNotAndStartTimeLessThanAndEndTimeGreaterThan(
            Long gateId, Long id, Instant newEnd, Instant newStart);

    @Query("select distinct a.gateId from GateAssignment a where a.startTime < :end and a.endTime > :start")
    Set<Long> findBusyGateIds(@Param("start") Instant start, @Param("end") Instant end);
}
