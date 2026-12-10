package com.mdt.maritime.vessel;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface VesselEventRepository extends JpaRepository<VesselEvent, UUID> {

    @Query("""
            select e from VesselEvent e
            where (e.mmsi = :mmsi or e.otherMmsi = :mmsi) and e.endedAt >= :from and e.startedAt <= :to
            order by e.startedAt""")
    List<VesselEvent> forShip(long mmsi, Instant from, Instant to);

    @Query("""
            select e from VesselEvent e
            where e.endedAt >= :from and e.startedAt <= :to and e.confidence >= :minConfidence
            order by e.confidence desc, e.startedAt desc
            limit 500""")
    List<VesselEvent> between(Instant from, Instant to, double minConfidence);
}
