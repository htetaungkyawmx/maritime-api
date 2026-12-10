package com.mdt.maritime.common;

import java.util.List;
import java.util.Locale;

/**
 * Writes KML, which Google Earth, most chart plotters and SAR planning tools open. Colours are KML's aabbggrr.
 * Coordinates are [lon, lat], as in GeoJSON.
 */
public final class Kml {

    public static final String MEDIA_TYPE = "application/vnd.google-earth.kml+xml";

    private final StringBuilder out = new StringBuilder();

    public Kml(String name, String description) {
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<kml xmlns=\"http://www.opengis.net/kml/2.2\">\n<Document>\n")
                .append("<name>").append(escape(name)).append("</name>\n");
        if (description != null) {
            out.append("<description>").append(escape(description)).append("</description>\n");
        }
    }

    /** @param line aabbggrr; @param fill aabbggrr, or null for no fill */
    public Kml style(String id, String line, double width, String fill) {
        out.append("<Style id=\"").append(escape(id)).append("\"><LineStyle><color>").append(line).append("</color><width>")
                .append(String.format(Locale.ROOT, "%.1f", width)).append("</width></LineStyle><PolyStyle>")
                .append(fill == null ? "<fill>0</fill>" : "<color>" + fill + "</color>").append("</PolyStyle>")
                .append("<IconStyle><color>").append(line).append("</color></IconStyle></Style>\n");
        return this;
    }

    public Kml folder(String name) {
        out.append("<Folder><name>").append(escape(name)).append("</name>\n");
        return this;
    }

    public Kml endFolder() {
        out.append("</Folder>\n");
        return this;
    }

    public Kml point(String name, String description, String style, double lat, double lon) {
        open(name, description, style);
        out.append(String.format(Locale.ROOT, "<Point><coordinates>%.6f,%.6f</coordinates></Point>", lon, lat));
        return close();
    }

    public Kml line(String name, String description, String style, List<List<Double>> lonLat) {
        open(name, description, style);
        out.append("<LineString><tessellate>1</tessellate><coordinates>").append(coordinates(lonLat)).append("</coordinates></LineString>");
        return close();
    }

    /** The first ring is the outside, any others are holes. */
    public Kml polygon(String name, String description, String style, List<List<List<Double>>> rings) {
        if (rings.isEmpty()) {
            return this;
        }
        open(name, description, style);
        out.append("<Polygon><outerBoundaryIs><LinearRing><coordinates>").append(coordinates(closed(rings.getFirst())))
                .append("</coordinates></LinearRing></outerBoundaryIs>");
        for (List<List<Double>> hole : rings.subList(1, rings.size())) {
            out.append("<innerBoundaryIs><LinearRing><coordinates>").append(coordinates(closed(hole)))
                    .append("</coordinates></LinearRing></innerBoundaryIs>");
        }
        out.append("</Polygon>");
        return close();
    }

    public String build() {
        return out + "</Document>\n</kml>\n";
    }

    private void open(String name, String description, String style) {
        out.append("<Placemark><name>").append(escape(name)).append("</name>");
        if (description != null) {
            out.append("<description>").append(escape(description)).append("</description>");
        }
        if (style != null) {
            out.append("<styleUrl>#").append(escape(style)).append("</styleUrl>");
        }
    }

    private Kml close() {
        out.append("</Placemark>\n");
        return this;
    }

    private static List<List<Double>> closed(List<List<Double>> ring) {
        if (ring.isEmpty() || ring.getFirst().equals(ring.getLast())) {
            return ring;
        }
        List<List<Double>> c = new java.util.ArrayList<>(ring);
        c.add(ring.getFirst());
        return c;
    }

    private static String coordinates(List<List<Double>> lonLat) {
        StringBuilder sb = new StringBuilder();
        for (List<Double> p : lonLat) {
            sb.append(String.format(Locale.ROOT, "%.6f,%.6f ", p.get(0), p.get(1)));
        }
        return sb.toString().strip();
    }

    public static String escape(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (char c : text.toCharArray()) {
            switch (c) {
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '&' -> sb.append("&amp;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&apos;");
                default -> {
                    // characters XML 1.0 does not allow are left out
                    if (c >= 0x20 || c == '\n' || c == '\r' || c == '\t') {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }
}
