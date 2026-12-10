package com.mdt.maritime.alert;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AlertRepository extends JpaRepository<Alert, UUID> {

    @EntityGraph(attributePaths = {"detection", "event"})
    List<Alert> findTop100ByOrderByCreatedAtDesc();

    @EntityGraph(attributePaths = {"detection", "event"})
    List<Alert> findTop100ByAcknowledgedAtIsNullOrderByCreatedAtDesc();

    @EntityGraph(attributePaths = {"detection", "event"})
    List<Alert> findByDetection_ImageIdOrderByCreatedAt(UUID imageId);

    boolean existsByDetection_IdAndKind(UUID detectionId, Alert.Kind kind);

    Optional<Alert> findByEvent_Id(UUID eventId);

    @Override
    @EntityGraph(attributePaths = {"detection", "event"})
    Optional<Alert> findById(UUID id);
}
