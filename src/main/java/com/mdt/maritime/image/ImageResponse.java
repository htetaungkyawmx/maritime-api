package com.mdt.maritime.image;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ImageResponse(UUID id, String filename, Sensor sensor, String provider, Double cloudCoverPct,
                            Instant capturedAt, List<Double> bbox, long sizeBytes, Instant createdAt) {

    public static ImageResponse from(SatelliteImage i) {
        return new ImageResponse(i.getId(), i.getFilename(), i.getSensor(), i.getProvider(), i.getCloudCoverPct(),
                i.getCapturedAt(), List.of(i.getMinLon(), i.getMinLat(), i.getMaxLon(), i.getMaxLat()),
                i.getSizeBytes(), i.getCreatedAt());
    }
}
