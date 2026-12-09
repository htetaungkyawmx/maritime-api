package com.mdt.maritime.ais;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface AisImportRepository extends JpaRepository<AisImport, UUID> {

    List<AisImport> findTop50ByOrderByCreatedAtDesc();

    /** Files whose time span comes within reach of {@code from}..{@code to}. */
    @Query("select i from AisImport i where i.positions > 0 and i.firstAt <= :to and i.lastAt >= :from")
    List<AisImport> overlapping(Instant from, Instant to);
}
