package com.mdt.maritime.alert;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface AlertRepository extends JpaRepository<Alert, UUID> {

    @EntityGraph(attributePaths = {"detection", "event"})
    List<Alert> findTop100ByOrderByCreatedAtDesc();

    @EntityGraph(attributePaths = {"detection", "event"})
    List<Alert> findTop100ByAcknowledgedAtIsNullOrderByCreatedAtDesc();

    @EntityGraph(attributePaths = {"detection", "event"})
    List<Alert> findByDetection_ImageIdOrderByCreatedAt(UUID imageId);

    boolean existsByDetection_IdAndKind(UUID detectionId, Alert.Kind kind);

    Optional<Alert> findByEvent_Id(UUID eventId);

    /** Whether the same ship (and, for a meeting, the same other ship) already has an open alert of the same kind. */
    @Query("""
            select count(a) > 0 from Alert a join a.event o, VesselEvent e
            where e.id = :eventId and o.id <> e.id and o.mmsi = e.mmsi and o.kind = e.kind
              and coalesce(o.otherMmsi, 0) = coalesce(e.otherMmsi, 0) and a.acknowledgedAt is null""")
    boolean openForSameShipAndKind(UUID eventId);

    @Override
    @EntityGraph(attributePaths = {"detection", "event"})
    Optional<Alert> findById(UUID id);
}
