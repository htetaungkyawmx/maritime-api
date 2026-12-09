package com.mdt.maritime.common;

import java.util.List;
import java.util.UUID;

/** GeoJSON types, ready for map libraries. Coordinates are always [lon, lat]. */
public final class GeoJson {

    private GeoJson() {
    }

    public record Geometry(String type, Object coordinates) {
        public static Geometry point(double lat, double lon) {
            return new Geometry("Point", List.of(lon, lat));
        }

        public static Geometry line(List<List<Double>> lonLat) {
            return new Geometry("LineString", lonLat);
        }
    }

    public record Feature<P>(String type, UUID id, Geometry geometry, P properties) {
        public Feature(UUID id, Geometry geometry, P properties) {
            this("Feature", id, geometry, properties);
        }
    }

    public record FeatureCollection<P>(String type, List<Feature<P>> features) {
        public FeatureCollection(List<Feature<P>> features) {
            this("FeatureCollection", features);
        }
    }
}
