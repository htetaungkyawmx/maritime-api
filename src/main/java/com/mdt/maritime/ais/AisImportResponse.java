package com.mdt.maritime.ais;

import java.time.Instant;
import java.util.UUID;

/**
 * @param positions new positions stored; a report already loaded is not counted again
 * @param duplicates reports in the file that were already loaded; only known right after loading
 * @param skipped rows that could not be used
 */
public record AisImportResponse(UUID id, String filename, int positions, Integer duplicates, int skipped, int ships,
                                Instant firstAt, Instant lastAt, double[] bbox, String importedBy, Instant createdAt) {

    static AisImportResponse from(AisImport i, Integer duplicates) {
        double[] bbox = i.getMinLon() == null ? null : new double[] {i.getMinLon(), i.getMinLat(), i.getMaxLon(), i.getMaxLat()};
        return new AisImportResponse(i.getId(), i.getFilename(), i.getPositions(), duplicates, i.getSkipped(), i.getShips(),
                i.getFirstAt(), i.getLastAt(), bbox, i.getImportedBy(), i.getCreatedAt());
    }
}
