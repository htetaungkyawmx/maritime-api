package com.mdt.maritime.common;

/** Map rectangle in degrees. Order follows GeoJSON: minLon, minLat, maxLon, maxLat. */
public record BoundingBox(double minLon, double minLat, double maxLon, double maxLat) {

    public BoundingBox {
        boolean valid = minLon >= -180 && maxLon <= 180 && minLat >= -90 && maxLat <= 90
                && minLon < maxLon && minLat < maxLat;
        if (!valid) {
            throw Errors.badRequest("Invalid bounding box: need minLon < maxLon (-180..180) and minLat < maxLat (-90..90)");
        }
    }

    public static BoundingBox parse(String text) {
        String[] p = text.split(",");
        if (p.length != 4) {
            throw Errors.badRequest("bbox must be minLon,minLat,maxLon,maxLat");
        }
        try {
            return new BoundingBox(Double.parseDouble(p[0].trim()), Double.parseDouble(p[1].trim()),
                    Double.parseDouble(p[2].trim()), Double.parseDouble(p[3].trim()));
        } catch (NumberFormatException e) {
            throw Errors.badRequest("bbox must contain four numbers");
        }
    }
}
