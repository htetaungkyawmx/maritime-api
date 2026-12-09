package com.mdt.maritime.detection;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface DetectionRepository extends JpaRepository<Detection, UUID>, JpaSpecificationExecutor<Detection> {
    List<Detection> findByImageIdOrderByConfidenceDesc(UUID imageId);
}
