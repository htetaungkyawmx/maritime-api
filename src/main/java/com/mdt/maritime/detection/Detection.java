package com.mdt.maritime.detection;

import com.mdt.maritime.ai.AiEngine;
import com.mdt.maritime.ai.Explanation;
import com.mdt.maritime.image.SatelliteImage;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Detection {

    public enum Status { UNVERIFIED, CONFIRMED, REJECTED }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    private UUID jobId;
    private UUID imageId;
    private String label;
    private double confidence;
    private double lat;
    private double lon;
    @JdbcTypeCode(SqlTypes.JSON)
    private Explanation explanation;
    /** The shape found, as [lon, lat] corners of a closed ring, or null. */
    @JdbcTypeCode(SqlTypes.JSON)
    private List<List<Double>> outline;
    private String model;
    @Enumerated(EnumType.STRING)
    private Status status;
    private String reviewedBy;
    private String reviewNote;
    private Instant reviewedAt;
    /** When the satellite took the picture: where the object was then, not now. */
    private Instant capturedAt;
    private Instant createdAt;

    public Detection(UUID jobId, SatelliteImage image, AiEngine.Finding finding, String model) {
        this.jobId = jobId;
        this.imageId = image.getId();
        this.label = finding.label();
        this.confidence = finding.confidence();
        this.lat = finding.lat();
        this.lon = finding.lon();
        this.explanation = finding.explanation();
        this.outline = finding.outline();
        this.model = model;
        this.status = Status.UNVERIFIED;
        this.capturedAt = image.getCapturedAt();
        this.createdAt = Instant.now();
    }

    void review(Status status, String reviewer, String note) {
        this.status = status;
        this.reviewedBy = reviewer;
        this.reviewNote = note;
        this.reviewedAt = Instant.now();
    }
}
