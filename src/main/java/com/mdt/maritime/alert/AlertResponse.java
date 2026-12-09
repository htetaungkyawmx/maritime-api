package com.mdt.maritime.alert;

import com.mdt.maritime.detection.Detection;
import java.time.Instant;
import java.util.UUID;

public record AlertResponse(UUID id, UUID detectionId, Alert.Severity severity, Alert.Kind kind, String message, String label,
                            double confidence, double lat, double lon, String model, Instant createdAt,
                            String acknowledgedBy, Instant acknowledgedAt) {

    public static AlertResponse from(Alert a) {
        Detection d = a.getDetection();
        return new AlertResponse(a.getId(), d.getId(), a.getSeverity(), a.getKind(), a.getMessage(), d.getLabel(),
                d.getConfidence(), d.getLat(), d.getLon(), d.getModel(), a.getCreatedAt(),
                a.getAcknowledgedBy(), a.getAcknowledgedAt());
    }
}
