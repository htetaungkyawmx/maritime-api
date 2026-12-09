package com.mdt.maritime.image;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class SatelliteImage {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    private String filename;
    private String storedPath;
    private long sizeBytes;
    @Enumerated(EnumType.STRING)
    private Sensor sensor;
    private String provider;
    private Double cloudCoverPct;
    private Instant capturedAt;
    private double minLon;
    private double minLat;
    private double maxLon;
    private double maxLat;
    private Instant createdAt;
}
