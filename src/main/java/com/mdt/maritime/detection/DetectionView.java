package com.mdt.maritime.detection;

import com.mdt.maritime.ai.Explanation;
import com.mdt.maritime.common.GeoJson.Feature;
import com.mdt.maritime.common.GeoJson.Geometry;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The "properties" part of a detection's GeoJSON feature. */
public record DetectionView(UUID jobId, UUID imageId, String label, double confidence, Explanation explanation,
                            String model, Detection.Status status, String reviewedBy, String reviewNote,
                            Instant reviewedAt, Instant capturedAt, List<List<Double>> outline) {

    public static Feature<DetectionView> feature(Detection d) {
        return new Feature<>(d.getId(), Geometry.point(d.getLat(), d.getLon()),
                new DetectionView(d.getJobId(), d.getImageId(), d.getLabel(), d.getConfidence(), d.getExplanation(),
                        d.getModel(), d.getStatus(), d.getReviewedBy(), d.getReviewNote(), d.getReviewedAt(),
                        d.getCapturedAt(), d.getOutline()));
    }
}
