package com.mdt.maritime.ais;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Reads AIS positions from a CSV file. Column names from the common sources are understood: NOAA MarineCadastre
 * (MMSI, BaseDateTime, LAT, LON, SOG, COG, Heading, VesselName, VesselType), the Danish Maritime Authority
 * (# Timestamp, MMSI, Latitude, Longitude, SOG, COG, Heading, Name, Ship type) and plain names such as
 * mmsi, time, lat, lon, speed, course, name, type. Times without a zone are taken as UTC.
 *
 * <p>A row that cannot be used (no MMSI, no time, a position of "not available") is counted and skipped.
 */
final class AisCsv {

    /** At most this many usable rows are kept from one file; rows outside a {@link Window} do not count. */
    static final int MAX_ROWS = 2_000_000;

    private static final Map<String, Set<String>> NAMES = Map.of(
            "mmsi", Set.of("mmsi", "userid", "shipid"),
            "time", Set.of("timestamp", "basedatetime", "time", "datetime", "timeutc", "utc", "seenat", "positiontime", "date"),
            "lat", Set.of("lat", "latitude"),
            "lon", Set.of("lon", "lng", "long", "longitude"),
            "sog", Set.of("sog", "speed", "speedoverground", "sogkn", "sogknots"),
            "cog", Set.of("cog", "course", "courseoverground"),
            "heading", Set.of("heading", "trueheading", "hdg"),
            "name", Set.of("name", "vesselname", "shipname", "vessel"),
            "type", Set.of("shiptype", "vesseltype", "type", "shiptypename"));

    private static final Pattern EPOCH = Pattern.compile("\\d{9,13}(\\.\\d+)?");
    private static final Pattern COMPACT_OFFSET = Pattern.compile("([+-]\\d{2})(\\d{2})$");
    private static final DateTimeFormatter DANISH = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss", Locale.ROOT);

    /** @param outside rows left out because they are outside the {@link Window} */
    record Totals(int rows, int skipped, int outside) {
    }

    /** Only reports in this area and time are kept, e.g. around one picture from a whole day of AIS. */
    record Window(Instant from, Instant to, double minLon, double minLat, double maxLon, double maxLat) {

        boolean contains(Instant at, double lat, double lon) {
            return !at.isBefore(from) && !at.isAfter(to) && lat >= minLat && lat <= maxLat && lon >= minLon && lon <= maxLon;
        }
    }

    static class Unreadable extends RuntimeException {
        Unreadable(String message) {
            super(message);
        }
    }

    private AisCsv() {
    }

    /** Hands every usable row to {@code out}, in file order. */
    static Totals read(InputStream in, Consumer<AisReport> out) throws IOException {
        return read(in, null, out);
    }

    /** Hands every usable row inside {@code window} (null: everywhere, any time) to {@code out}, in file order. */
    static Totals read(InputStream in, Window window, Consumer<AisReport> out) throws IOException {
        BufferedReader lines = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        String header = lines.readLine();
        if (header == null) {
            throw new Unreadable("The file is empty");
        }
        header = header.replace("﻿", "");
        char separator = separator(header);
        Map<String, Integer> column = columns(split(header, separator));
        for (String needed : List.of("mmsi", "time", "lat", "lon")) {
            if (!column.containsKey(needed)) {
                throw new Unreadable("No " + needed + " column. Columns need names such as MMSI, BaseDateTime or "
                        + "timestamp, LAT or latitude, LON or longitude");
            }
        }
        int rows = 0;
        int skipped = 0;
        int outside = 0;
        int kept = 0;
        for (String line = lines.readLine(); line != null; line = lines.readLine()) {
            if (line.isBlank()) {
                continue;
            }
            rows++;
            AisReport report = report(split(line, separator), column, window);
            if (report == null) {
                skipped++;
            } else if (report == OUTSIDE) {
                outside++;
            } else {
                if (++kept > MAX_ROWS) {
                    throw new Unreadable("More than %,d rows: split the file".formatted(MAX_ROWS));
                }
                out.accept(report);
            }
        }
        return new Totals(rows, skipped, outside);
    }

    private static final AisReport OUTSIDE = new AisReport(0, Instant.EPOCH, 0, 0, null, null, null, null, null);

    /**
     * Ships and the boats they carry. Not ships: aids to navigation (99…), search and rescue aircraft (111…),
     * distress beacons (970…974…), handheld radios (8…) and coast stations (0…).
     */
    static boolean isShip(long mmsi) {
        long first = mmsi / 100_000_000L;
        return first >= 2 && first <= 7 || mmsi / 10_000_000L == 98;
    }

    private static char separator(String header) {
        char best = ',';
        long most = header.chars().filter(c -> c == ',').count();
        for (char c : new char[] {';', '\t', '|'}) {
            long n = header.chars().filter(x -> x == c).count();
            if (n > most) {
                best = c;
                most = n;
            }
        }
        return best;
    }

    private static Map<String, Integer> columns(List<String> header) {
        Map<String, Integer> column = new HashMap<>();
        for (int i = 0; i < header.size(); i++) {
            String name = header.get(i).toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
            for (var known : NAMES.entrySet()) {
                if (known.getValue().contains(name)) {
                    column.putIfAbsent(known.getKey(), i);
                }
            }
        }
        return column;
    }

    /** Splits one line, allowing quoted fields with the separator or doubled quotes inside. */
    static List<String> split(String line, char separator) {
        List<String> fields = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    field.append('"');
                    i++;
                } else if (c == '"') {
                    quoted = false;
                } else {
                    field.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == separator) {
                fields.add(field.toString().trim());
                field.setLength(0);
            } else {
                field.append(c);
            }
        }
        fields.add(field.toString().trim());
        return fields;
    }

    private static AisReport report(List<String> fields, Map<String, Integer> column, Window window) {
        Long mmsi = whole(get(fields, column, "mmsi"));
        Instant at = time(get(fields, column, "time"));
        Double lat = number(get(fields, column, "lat"));
        Double lon = number(get(fields, column, "lon"));
        // 91 and 181 mean "not available"; 0, 0 is a common fault
        if (mmsi == null || mmsi < 100_000_000L || mmsi > 999_999_999L || at == null || lat == null || lon == null
                || Math.abs(lat) > 90 || Math.abs(lon) > 180 || (lat == 0 && lon == 0) || !isShip(mmsi)) {
            return null;
        }
        if (window != null && !window.contains(at, lat, lon)) {
            return OUTSIDE;
        }
        Double sog = number(get(fields, column, "sog"));
        Double cog = number(get(fields, column, "cog"));
        Double heading = number(get(fields, column, "heading"));
        return new AisReport(mmsi, at, lat, lon,
                sog == null || sog < 0 || sog >= 102.3 ? null : sog,
                cog == null || cog < 0 || cog >= 360 ? null : cog,
                heading == null || heading < 0 || heading >= 360 ? null : heading,
                name(get(fields, column, "name")),
                ShipTypes.describe(get(fields, column, "type")));
    }

    private static String get(List<String> fields, Map<String, Integer> column, String name) {
        Integer i = column.get(name);
        return i == null || i >= fields.size() || fields.get(i).isEmpty() ? null : fields.get(i);
    }

    private static Double number(String s) {
        if (s == null) {
            return null;
        }
        try {
            double v = Double.parseDouble(s.replace(',', '.'));
            return Double.isFinite(v) ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Long whole(String s) {
        Double v = number(s);
        return v == null || v != Math.rint(v) ? null : v.longValue();
    }

    /** AIS pads names with @ and spaces. */
    private static String name(String s) {
        if (s == null) {
            return null;
        }
        String clean = s.replace('@', ' ').strip();
        return clean.isEmpty() ? null : clean;
    }

    static Instant time(String s) {
        if (s == null) {
            return null;
        }
        String t = s.strip();
        try {
            if (EPOCH.matcher(t).matches()) {
                double v = Double.parseDouble(t);
                return v > 1e11 ? Instant.ofEpochMilli((long) v) : Instant.ofEpochSecond((long) v);
            }
            if (t.length() > 2 && t.charAt(2) == '/') {
                return LocalDateTime.parse(t, DANISH).toInstant(ZoneOffset.UTC);
            }
            // "2026-12-09 02:30:00.123 +0000 UTC" and the like
            t = t.replaceFirst("\\s*UTC$", "").replaceFirst("^(\\d{4}-\\d{2}-\\d{2})[ T]", "$1T").replaceFirst("\\s+(?=[+-]\\d{2}:?\\d{2}$)", "");
            t = COMPACT_OFFSET.matcher(t).replaceFirst("$1:$2");
            if (t.endsWith("Z") || t.matches(".*T.*[+-]\\d{2}:\\d{2}$")) {
                return OffsetDateTime.parse(t).toInstant();
            }
            return LocalDateTime.parse(t).toInstant(ZoneOffset.UTC);
        } catch (DateTimeParseException | NumberFormatException e) {
            return null;
        }
    }
}
