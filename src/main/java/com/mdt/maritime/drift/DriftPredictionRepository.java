package com.mdt.maritime.drift;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DriftPredictionRepository extends JpaRepository<DriftPrediction, UUID> {
    List<DriftPrediction> findByDetectionIdInOrderByCreatedAtDesc(Collection<UUID> detectionIds);
}
