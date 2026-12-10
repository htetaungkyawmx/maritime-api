package com.mdt.maritime.alert;

import com.mdt.maritime.detection.Detection;
import com.mdt.maritime.vessel.VesselEvent;
import java.time.Instant;
import java.util.UUID;

/**
 * @param detectionId what was seen in a picture; null for SUSPICIOUS alerts
 * @param eventId the behaviour in a ship's track, for SUSPICIOUS alerts; else null
 * @param mmsi the ship, for SUSPICIOUS alerts
 * @param label what was seen, or for SUSPICIOUS alerts the kind of behaviour, e.g. AIS_GAP
 */
public record AlertResponse(UUID id, UUID detectionId, UUID eventId, Long mmsi, Alert.Severity severity, Alert.Kind kind,
                            String message, String label, double confidence, double lat, double lon, String model,
                            Instant createdAt, String acknowledgedBy, Instant acknowledgedAt) {

    public static AlertResponse from(Alert a) {
        Detection d = a.getDetection();
        if (d == null) {
            VesselEvent e = a.getEvent();
            return new AlertResponse(a.getId(), null, e.getId(), e.getMmsi(), a.getSeverity(), a.getKind(), a.getMessage(),
                    e.kindName(), e.getConfidence(), e.getLat(), e.getLon(), "AIS track analysis", a.getCreatedAt(),
                    a.getAcknowledgedBy(), a.getAcknowledgedAt());
        }
        return new AlertResponse(a.getId(), d.getId(), null, null, a.getSeverity(), a.getKind(), a.getMessage(), d.getLabel(),
                d.getConfidence(), d.getLat(), d.getLon(), d.getModel(), a.getCreatedAt(),
                a.getAcknowledgedBy(), a.getAcknowledgedAt());
    }
}
