package com.skyops.repo;

import com.skyops.domain.Gate;
import com.skyops.domain.GateStatus;
import org.springframework.data.jpa.repository.JpaRepository;

public interface GateRepository extends JpaRepository<Gate, Long> {
    boolean existsByIdAndStatus(Long id, GateStatus status);
}
