package com.mdt.maritime.vessel;

import com.mdt.maritime.ai.Explanation;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Behaviour worth a second look in a ship's AIS track; see {@link TrackAnalyser}. Written by {@link VesselService}. */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class VesselEvent {

    @Id
    private UUID id;
    @Enumerated(EnumType.STRING)
    private TrackAnalyser.Kind kind;
    private long mmsi;
    private Long otherMmsi;
    private String name;
    private Instant startedAt;
    private Instant endedAt;
    private double lat;
    private double lon;
    private double confidence;
    @JdbcTypeCode(SqlTypes.JSON)
    private Explanation explanation;
    private Instant createdAt;

    /** AIS_GAP, LOITERING, MEETING, POSITION_JUMP or IDENTITY_CHANGE. */
    public String kindName() {
        return kind.name();
    }

    /** "AIS gap", "Loitering", ... for messages. */
    public String kindInWords() {
        String k = kind.name().replace('_', ' ').toLowerCase(java.util.Locale.ROOT);
        return k.startsWith("ais") ? "AIS" + k.substring(3) : Character.toUpperCase(k.charAt(0)) + k.substring(1);
    }
}
