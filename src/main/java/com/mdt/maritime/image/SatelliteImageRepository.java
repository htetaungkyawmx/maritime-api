package com.mdt.maritime.image;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SatelliteImageRepository extends JpaRepository<SatelliteImage, UUID> {
    List<SatelliteImage> findTop100ByOrderByCreatedAtDesc();

    java.util.Optional<SatelliteImage> findFirstByFilename(String filename);
}
