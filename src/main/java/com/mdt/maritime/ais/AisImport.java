package com.mdt.maritime.ais;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** One AIS file loaded: how much it held, and the area and time span it covers. */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class AisImport {

    @Id
    private UUID id;
    private String filename;
    private int positions;
    private int skipped;
    private int ships;
    private Instant firstAt;
    private Instant lastAt;
    private Double minLat;
    private Double minLon;
    private Double maxLat;
    private Double maxLon;
    private String importedBy;
    private Instant createdAt;

    AisImport(String filename, String importedBy) {
        this.id = UUID.randomUUID();
        this.filename = filename;
        this.importedBy = importedBy;
        this.createdAt = Instant.now();
    }

    void finish(int positions, int skipped, int ships, Instant firstAt, Instant lastAt,
                double minLat, double minLon, double maxLat, double maxLon) {
        this.positions = positions;
        this.skipped = skipped;
        this.ships = ships;
        this.firstAt = firstAt;
        this.lastAt = lastAt;
        this.minLat = minLat;
        this.minLon = minLon;
        this.maxLat = maxLat;
        this.maxLon = maxLon;
    }

    AisMatcher.Cover cover() {
        return new AisMatcher.Cover(filename, firstAt, lastAt, minLat, minLon, maxLat, maxLon);
    }
}
