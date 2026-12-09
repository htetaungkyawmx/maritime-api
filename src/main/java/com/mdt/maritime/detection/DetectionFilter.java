package com.mdt.maritime.detection;

import com.mdt.maritime.common.BoundingBox;
import com.mdt.maritime.common.Errors;
import jakarta.persistence.criteria.Predicate;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.domain.Specification;

/** Query parameters of GET /detections. Every one is optional. */
record DetectionFilter(
        String bbox,
        @DecimalMin("-90") @DecimalMax("90") Double lat,
        @DecimalMin("-180") @DecimalMax("180") Double lon,
        @Positive @Max(5000) Double radiusKm,
        String label,
        @DecimalMin("0") @DecimalMax("1") Double minConfidence,
        Detection.Status status,
        UUID jobId,
        UUID imageId,
        Instant from,
        Instant to,
        @Min(1) @Max(1000) Integer limit) {

    private static final double KM_PER_DEGREE_LAT = 110.5;

    int limitOrDefault() {
        return limit == null ? 100 : limit;
    }

    Specification<Detection> toSpecification() {
        BoundingBox box = bbox == null || bbox.isBlank() ? null : BoundingBox.parse(bbox);
        boolean nearby = lat != null && lon != null && radiusKm != null;
        if (!nearby && (lat != null || lon != null || radiusKm != null)) {
            throw Errors.badRequest("lat, lon and radiusKm must be given together");
        }
        return (root, query, cb) -> {
            List<Predicate> all = new ArrayList<>();
            if (box != null) {
                all.add(cb.between(root.<Double>get("lat"), box.minLat(), box.maxLat()));
                all.add(cb.between(root.<Double>get("lon"), box.minLon(), box.maxLon()));
            }
            if (nearby) {
                // The cheap latitude band uses the index; distance_km then checks what is left.
                double band = radiusKm / KM_PER_DEGREE_LAT;
                all.add(cb.between(root.<Double>get("lat"), lat - band, lat + band));
                all.add(cb.lessThanOrEqualTo(cb.function("distance_km", Double.class,
                        root.get("lat"), root.get("lon"), cb.literal(lat), cb.literal(lon)), radiusKm));
            }
            if (label != null && !label.isBlank()) {
                all.add(cb.equal(root.get("label"), label));
            }
            if (minConfidence != null) {
                all.add(cb.greaterThanOrEqualTo(root.<Double>get("confidence"), minConfidence));
            }
            if (status != null) {
                all.add(cb.equal(root.get("status"), status));
            }
            if (jobId != null) {
                all.add(cb.equal(root.get("jobId"), jobId));
            }
            if (imageId != null) {
                all.add(cb.equal(root.get("imageId"), imageId));
            }
            if (from != null) {
                all.add(cb.greaterThanOrEqualTo(root.<Instant>get("capturedAt"), from));
            }
            if (to != null) {
                all.add(cb.lessThanOrEqualTo(root.<Instant>get("capturedAt"), to));
            }
            return cb.and(all.toArray(Predicate[]::new));
        };
    }
}
