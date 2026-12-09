package com.mdt.maritime.drift;

import com.mdt.maritime.ai.Explanation;
import com.mdt.maritime.detection.Detection;
import jakarta.persistence.Entity;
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
public class DriftPrediction {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    private UUID detectionId;
    private Instant startTime;
    private int hours;
    /** Wind and current where the object was at the start of each hour (older rows hold one constant entry). */
    @JdbcTypeCode(SqlTypes.JSON)
    private List<Conditions> conditions;
    private String conditionsSource;
    @JdbcTypeCode(SqlTypes.JSON)
    private List<DriftPoint> path;
    private double confidence;
    private Integer ashoreHour;
    /** Many varied runs, hour by hour; null for predictions made before they were added. */
    @JdbcTypeCode(SqlTypes.JSON)
    private Spread spread;
    @JdbcTypeCode(SqlTypes.JSON)
    private Explanation explanation;
    private String model;
    private Instant createdAt;

    DriftPrediction(Detection detection, int hours, String conditionsSource, DriftModel.Result result, Spread spread) {
        this.detectionId = detection.getId();
        this.startTime = detection.getCapturedAt();
        this.hours = hours;
        this.conditions = result.used();
        this.conditionsSource = conditionsSource;
        this.path = result.path();
        this.confidence = result.confidence();
        this.ashoreHour = result.ashoreHour();
        this.spread = spread;
        this.explanation = result.explanation();
        this.model = DriftModel.NAME;
        this.createdAt = Instant.now();
    }
}
