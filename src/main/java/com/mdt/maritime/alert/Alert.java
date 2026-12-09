package com.mdt.maritime.alert;

import com.mdt.maritime.detection.Detection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Alert {

    public enum Severity { HIGH, MEDIUM }

    /** HAZARD: something found in the water. DARK_VESSEL: a ship that does not report itself over AIS. */
    public enum Kind { HAZARD, DARK_VESSEL }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    @ManyToOne(optional = false)
    private Detection detection;
    @Enumerated(EnumType.STRING)
    private Severity severity;
    @Enumerated(EnumType.STRING)
    private Kind kind;
    private String message;
    private Instant createdAt;
    private String acknowledgedBy;
    private Instant acknowledgedAt;

    Alert(Detection detection, Severity severity, String message) {
        this(detection, severity, Kind.HAZARD, message);
    }

    Alert(Detection detection, Severity severity, Kind kind, String message) {
        this.detection = detection;
        this.severity = severity;
        this.kind = kind;
        this.message = message;
        this.createdAt = Instant.now();
    }

    /** The first person to acknowledge stays on record. */
    void acknowledge(String by) {
        if (acknowledgedAt == null) {
            acknowledgedBy = by;
            acknowledgedAt = Instant.now();
        }
    }
}
