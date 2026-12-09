package com.mdt.maritime.drift;

import com.mdt.maritime.ai.Explanation;
import com.mdt.maritime.common.GeoJson.Geometry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * {@code line} draws the route on a map; {@code path} gives the time, search radius and confidence per hour.
 * {@code ashoreHour} is the hour by which it has reached land, or null if it stays at sea.
 * {@code spread} holds the many varied runs and their search areas; null for old predictions and in reports.
 */
public record DriftResponse(UUID id, UUID detectionId, Instant startTime, int hours, double confidence, Integer ashoreHour, String conditionsSource, String model,
                            Explanation explanation, Geometry line, List<Step> path, Spread spread, Instant createdAt) {

    public record Step(int hour, Instant time, double lat, double lon, double radiusKm, double confidence) {
    }

    public static DriftResponse from(DriftPrediction p) {
        return of(p, p.getSpread());
    }

    /** Without the runs, which are large and only needed to draw the map. */
    public static DriftResponse brief(DriftPrediction p) {
        return of(p, null);
    }

    private static DriftResponse of(DriftPrediction p, Spread spread) {
        return new DriftResponse(p.getId(), p.getDetectionId(), p.getStartTime(), p.getHours(), p.getConfidence(), p.getAshoreHour(), p.getConditionsSource(),
                p.getModel(), p.getExplanation(),
                Geometry.line(p.getPath().stream().map(s -> List.of(s.lon(), s.lat())).toList()),
                p.getPath().stream().map(s -> new Step(s.hour(), p.getStartTime().plus(Duration.ofHours(s.hour())),
                        s.lat(), s.lon(), s.radiusKm(), s.confidence())).toList(),
                spread, p.getCreatedAt());
    }
}
