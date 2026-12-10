package com.mdt.maritime.vessel;

import com.mdt.maritime.ai.Explanation;
import com.mdt.maritime.ai.Explanation.Factor;
import com.mdt.maritime.ais.AisReport;
import com.mdt.maritime.ais.ShipTypes;
import com.mdt.maritime.common.LandMask;
import com.mdt.maritime.common.Times;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Looks for behaviour worth a second look in ships' AIS tracks: going silent at sea, drifting or waiting at sea for
 * hours, meeting another ship at sea (as for a ship-to-ship transfer), positions that jump further than a ship can
 * sail, and a changed name or kind of ship. Each finding says why, with the numbers, and how sure it is; none is
 * proof. Satellite pictures are added by {@link SatelliteEvidence}.
 */
final class TrackAnalyser {

    /** Silent this long at sea: AIS class A ships report every 3 minutes at anchor, every 2 to 10 seconds under way. */
    static final Duration GAP = Duration.ofHours(2);
    /** Further than this from land counts as "at sea"; closer, ships wait at anchor or in port as a matter of course. */
    static final double AT_SEA_KM = 5;
    static final double LOITER_KN = 2;
    static final Duration LOITER_MIN = Duration.ofHours(3);
    static final double LOITER_RADIUS_KM = 5;
    static final double MEET_M = 500;
    static final double MEET_KN = 3;
    static final Duration MEET_MIN = Duration.ofHours(1);
    /** Tracks are compared at this step, between reports no more than {@link #MAX_INTERPOLATE} apart. */
    static final Duration STEP = Duration.ofMinutes(10);
    static final Duration MAX_INTERPOLATE = Duration.ofMinutes(30);
    /** Faster than this between two reports, and further than {@link #JUMP_MIN_KM}: no ship sails like that. */
    static final double JUMP_KN = 50;
    static final double JUMP_MIN_KM = 2;
    /** Ships whose work is to wait, meet other ships or go slowly: their ordinary work is not suspicious. */
    static final Set<String> SERVICE = Set.of("tug", "towing vessel", "pilot boat", "port tender", "search and rescue vessel",
            "law enforcement vessel", "dredger", "diving vessel", "military ship", "medical transport");
    static final Set<String> FISHING = Set.of("fishing boat");
    private static final double KN = 1852.0 / 3600;

    /** A gap counts only this far inside the area AIS was received for: a ship at the edge may simply have left it. */
    static final double EDGE_KM = 2;

    enum Kind { AIS_GAP, LOITERING, MEETING, POSITION_JUMP, IDENTITY_CHANGE }

    /**
     * Where and when AIS was received. Silence means something only well inside it: AIS loaded for one area cannot
     * tell a ship that stopped transmitting from one that sailed out of the area and kept transmitting.
     */
    interface Listened {
        /** How far inside the area received at that time the position is, in km; 0 outside it. */
        double kmInside(Instant at, double lat, double lon);

        /** For AIS heard everywhere, as in tests. */
        Listened EVERYWHERE = (at, lat, lon) -> Double.POSITIVE_INFINITY;

        static Listened of(List<Area> areas) {
            return (at, lat, lon) -> areas.stream().mapToDouble(a -> a.kmInside(at, lat, lon)).max().orElse(0);
        }
    }

    /** One AIS file's reach: the time and area it was received for. */
    record Area(Instant from, Instant to, double minLat, double minLon, double maxLat, double maxLon) {

        double kmInside(Instant at, double lat, double lon) {
            if (at.isBefore(from) || at.isAfter(to) || lat < minLat || lat > maxLat || lon < minLon || lon > maxLon) {
                return 0;
            }
            double kmPerDegLon = 111.195 * Math.cos(Math.toRadians(lat));
            return Math.min(Math.min(lat - minLat, maxLat - lat) * 111.195, Math.min(lon - minLon, maxLon - lon) * kmPerDegLon);
        }
    }

    record Event(Kind kind, long mmsi, Long otherMmsi, String name, Instant start, Instant end, double lat, double lon,
                 double confidence, Explanation explanation) {
    }

    private TrackAnalyser() {
    }

    /** @param tracks each ship's reports, in time order */
    static List<Event> analyse(Map<Long, List<AisReport>> tracks, LandMask land) {
        return analyse(tracks, land, Listened.EVERYWHERE);
    }

    /** @param listened where and when AIS was received, so that a ship leaving the area is not taken for silence */
    static List<Event> analyse(Map<Long, List<AisReport>> tracks, LandMask land, Listened listened) {
        List<Event> events = new ArrayList<>();
        for (List<AisReport> track : tracks.values()) {
            if (track.isEmpty()) {
                continue;
            }
            events.addAll(jumps(track));
            events.addAll(gaps(track, land, listened));
            events.addAll(loitering(track, land));
            identity(track).ifPresent(events::add);
        }
        events.addAll(meetings(tracks, land));
        events.sort(Comparator.comparing(Event::start));
        return events;
    }

    static List<Event> jumps(List<AisReport> track) {
        List<Event> events = new ArrayList<>();
        for (int i = 1; i < track.size(); i++) {
            AisReport a = track.get(i - 1);
            AisReport b = track.get(i);
            double km = km(a.lat(), a.lon(), b.lat(), b.lon());
            double hours = Math.max(1.0 / 3600, Duration.between(a.at(), b.at()).toMillis() / 3.6e6);
            double kn = km * 1000 / KN / 3600 / hours;
            if (km >= JUMP_MIN_KM && kn > JUMP_KN) {
                double confidence = Math.clamp(0.6 + (kn - JUMP_KN) / 1000, 0.6, 0.9);
                events.add(new Event(Kind.POSITION_JUMP, a.mmsi(), null, name(track), a.at(), b.at(), b.lat(), b.lon(),
                        round(confidence), new Explanation(
                        "Position jumped %s in %s, %.0f knots: false positions (spoofing), a faulty GPS, or two ships using one MMSI"
                                .formatted(distance(km), duration(Duration.between(a.at(), b.at())), kn),
                        List.of(new Factor("from", place(a)), new Factor("to", place(b)),
                                new Factor("speed", "%.0f knots needed; the fastest merchant ships make about 30".formatted(kn))))));
            }
        }
        return events;
    }

    static List<Event> gaps(List<AisReport> track, LandMask land) {
        return gaps(track, land, Listened.EVERYWHERE);
    }

    static List<Event> gaps(List<AisReport> track, LandMask land, Listened listened) {
        List<Event> events = new ArrayList<>();
        String kind = kind(track);
        for (int i = 1; i < track.size(); i++) {
            AisReport a = track.get(i - 1);
            AisReport b = track.get(i);
            Duration silent = Duration.between(a.at(), b.at());
            if (silent.compareTo(GAP) < 0 || !atSea(a, land) || !atSea(b, land)) {
                continue;
            }
            double hours = silent.toMillis() / 3.6e6;
            double km = km(a.lat(), a.lon(), b.lat(), b.lon());
            double madeGood = km * 1000 / KN / 3600 / hours;
            // Could it have sailed out of the area received and back, at the pace it was making, and kept transmitting?
            double insideA = listened.kmInside(a.at(), a.lat(), a.lon());
            double insideB = listened.kmInside(b.at(), b.lat(), b.lon());
            double pace = Math.max(madeGood, Math.max(knots(a), knots(b)));
            double outAndBackKn = (insideA + insideB) * 1000 / KN / 3600 / hours;
            if (insideA < EDGE_KM || insideB < EDGE_KM || outAndBackKn <= pace) {
                continue;
            }
            List<Factor> factors = new ArrayList<>();
            factors.add(new Factor("silent", "No AIS report for %s, from %s".formatted(duration(silent), Times.span(a.at(), b.at()))));
            factors.add(new Factor("last seen", place(a)));
            factors.add(new Factor("seen again", place(b)));
            if (Double.isFinite(outAndBackKn)) {
                factors.add(new Factor("area", String.format(Locale.ROOT,
                        "Went silent %s and came back %s inside the area AIS was received for: leaving it and coming back "
                                + "would take %.1f knots on average, and it was making %.1f", distance(insideA), distance(insideB),
                        outAndBackKn, pace)));
            }
            double confidence = Math.clamp(0.45 + 0.03 * hours, 0.5, 0.75);
            if (a.sogKn() != null && a.sogKn() >= 5) {
                double expectedKm = a.sogKn() * KN * 3600 * hours / 1000;
                if (km < 0.3 * expectedKm) {
                    confidence += 0.1;
                    factors.add(new Factor("movement", String.format(Locale.ROOT,
                            "Was making %.0f knots, but only %s from where it went silent: it stopped or went somewhere and came back while silent",
                            a.sogKn(), distance(km))));
                } else {
                    factors.add(new Factor("movement", String.format(Locale.ROOT,
                            "Moved %s while silent, %.0f knots on average; it was making %.0f knots", distance(km), madeGood, a.sogKn())));
                }
            } else {
                factors.add(new Factor("movement", String.format(Locale.ROOT, "Moved %s while silent, %.1f knots on average",
                        distance(km), madeGood)));
            }
            if (kind != null && SERVICE.contains(kind)) {
                confidence -= 0.15;
                factors.add(new Factor("kind", "A %s: often switches AIS off or is not required to keep it on".formatted(kind)));
            }
            factors.add(new Factor("caution", "AIS received from shore reaches about 40 nautical miles; further out, and in busy "
                    + "waters where messages collide, silence can be the receivers', not the ship's"));
            events.add(new Event(Kind.AIS_GAP, a.mmsi(), null, name(track), a.at(), b.at(), a.lat(), a.lon(), round(confidence),
                    new Explanation("AIS silent for %s at sea, %s from land".formatted(duration(silent),
                            "more than %.0f km".formatted(AT_SEA_KM)), factors)));
        }
        return events;
    }

    static List<Event> loitering(List<AisReport> track, LandMask land) {
        List<Event> events = new ArrayList<>();
        String kind = kind(track);
        if (kind != null && SERVICE.contains(kind)) {
            return events;
        }
        int start = -1;
        for (int i = 0; i <= track.size(); i++) {
            boolean slow = i < track.size() && slow(track, i) && atSea(track.get(i), land);
            if (slow && start < 0) {
                start = i;
            }
            if (!slow && start >= 0) {
                loiter(track, start, i - 1, kind).ifPresent(events::add);
                start = -1;
            }
        }
        return events;
    }

    private static java.util.Optional<Event> loiter(List<AisReport> track, int from, int to, String kind) {
        AisReport a = track.get(from);
        AisReport b = track.get(to);
        Duration time = Duration.between(a.at(), b.at());
        if (time.compareTo(LOITER_MIN) < 0) {
            return java.util.Optional.empty();
        }
        double lat = 0;
        double lon = 0;
        for (int i = from; i <= to; i++) {
            lat += track.get(i).lat() / (to - from + 1);
            lon += track.get(i).lon() / (to - from + 1);
        }
        double radius = 0;
        for (int i = from; i <= to; i++) {
            radius = Math.max(radius, km(lat, lon, track.get(i).lat(), track.get(i).lon()));
        }
        if (radius > LOITER_RADIUS_KM) {
            return java.util.Optional.empty(); // slow but going somewhere
        }
        double hours = time.toMillis() / 3.6e6;
        double confidence = Math.clamp(0.4 + 0.03 * hours, 0.45, 0.7);
        List<Factor> factors = new ArrayList<>();
        factors.add(new Factor("time", "Under %.0f knots for %s, from %s".formatted(LOITER_KN, duration(time), Times.span(a.at(), b.at()))));
        factors.add(new Factor("area", "Stayed within %s of %.4f, %.4f, more than %.0f km from land".formatted(
                distance(Math.max(radius, 0.01)), lat, lon, AT_SEA_KM)));
        if (kind != null && FISHING.contains(kind)) {
            confidence -= 0.15;
            factors.add(new Factor("kind", "A fishing boat: fishing is slow work at sea"));
        }
        factors.add(new Factor("caution", "Ships also wait at sea for a berth or orders; check charts for a designated anchorage here"));
        return java.util.Optional.of(new Event(Kind.LOITERING, a.mmsi(), null, name(track), a.at(), b.at(), round6(lat), round6(lon),
                round(confidence), new Explanation("Waited or drifted at sea for %s".formatted(duration(time)), factors)));
    }

    /**
     * Two ships within {@link #MEET_M} of each other, both slow, at sea, for at least {@link #MEET_MIN}: how
     * ship-to-ship transfers look, legal or not.
     */
    static List<Event> meetings(Map<Long, List<AisReport>> tracks, LandMask land) {
        Map<Long, String> kinds = new HashMap<>();
        tracks.forEach((mmsi, t) -> kinds.put(mmsi, kind(t)));
        Instant first = tracks.values().stream().filter(t -> !t.isEmpty()).map(t -> t.getFirst().at()).min(Comparator.naturalOrder()).orElse(null);
        Instant last = tracks.values().stream().filter(t -> !t.isEmpty()).map(t -> t.getLast().at()).max(Comparator.naturalOrder()).orElse(null);
        if (first == null) {
            return List.of();
        }
        Map<Long, Integer> cursor = new HashMap<>();
        record Pair(long a, long b) {
        }
        record Run(Instant start, Instant end, double minM, double lat, double lon, int steps) {
        }
        Map<Pair, Run> open = new HashMap<>();
        List<Event> events = new ArrayList<>();
        double cellDeg = 0.01;
        for (Instant t = first; !t.isAfter(last.plus(STEP)); t = t.plus(STEP)) {
            Map<Long, double[]> at = new HashMap<>();
            for (Map.Entry<Long, List<AisReport>> e : tracks.entrySet()) {
                String kind = kinds.get(e.getKey());
                if (kind != null && SERVICE.contains(kind)) {
                    continue;
                }
                double[] p = position(e.getValue(), t, cursor, e.getKey());
                if (p != null && p[2] <= MEET_KN) {
                    at.put(e.getKey(), p);
                }
            }
            Map<Long, List<Long>> cells = new HashMap<>();
            at.forEach((mmsi, p) -> cells.computeIfAbsent(cell(p[0], p[1], cellDeg), k -> new ArrayList<>()).add(mmsi));
            Map<Pair, double[]> close = new HashMap<>();
            for (Map.Entry<Long, double[]> e : at.entrySet()) {
                double[] p = e.getValue();
                long cy = (long) Math.floor(p[0] / cellDeg);
                long cx = (long) Math.floor(p[1] / cellDeg);
                for (long dy = -1; dy <= 1; dy++) {
                    for (long dx = -1; dx <= 1; dx++) {
                        for (long other : cells.getOrDefault((cy + dy) * 1_000_000L + cx + dx, List.of())) {
                            if (other <= e.getKey()) {
                                continue;
                            }
                            double[] q = at.get(other);
                            double m = km(p[0], p[1], q[0], q[1]) * 1000;
                            if (m <= MEET_M) {
                                close.put(new Pair(e.getKey(), other), new double[] {m, (p[0] + q[0]) / 2, (p[1] + q[1]) / 2});
                            }
                        }
                    }
                }
            }
            final Instant now = t;
            close.forEach((pair, c) -> open.merge(pair, new Run(now, now, c[0], c[1], c[2], 1),
                    (r, n) -> new Run(r.start(), now, Math.min(r.minM(), n.minM()), r.lat(), r.lon(), r.steps() + 1)));
            for (Pair pair : List.copyOf(open.keySet())) {
                Run r = open.get(pair);
                if (!close.containsKey(pair) || t.isAfter(last)) {
                    open.remove(pair);
                    // positions are held a while after a ship's last report; the meeting is only as long as both reported
                    Instant end = r.end();
                    for (Instant lastReport : List.of(tracks.get(pair.a()).getLast().at(), tracks.get(pair.b()).getLast().at())) {
                        end = end.isAfter(lastReport) ? lastReport : end;
                    }
                    Duration time = Duration.between(r.start(), end);
                    if (time.compareTo(MEET_MIN) >= 0 && atSea(r.lat(), r.lon(), land)) {
                        events.add(meeting(pair.a(), pair.b(), tracks, kinds, r.start(), end, r.minM(), r.lat(), r.lon()));
                    }
                }
            }
        }
        return events;
    }

    private static Event meeting(long a, long b, Map<Long, List<AisReport>> tracks, Map<Long, String> kinds, Instant start,
                                 Instant end, double minM, double lat, double lon) {
        Duration time = Duration.between(start, end);
        double hours = time.toMillis() / 3.6e6;
        double confidence = Math.clamp(0.5 + 0.05 * hours, 0.55, 0.8);
        String ka = kinds.get(a);
        String kb = kinds.get(b);
        List<Factor> factors = new ArrayList<>();
        factors.add(new Factor("ships", "%s and %s".formatted(who(a, tracks.get(a), ka), who(b, tracks.get(b), kb))));
        factors.add(new Factor("time", "Within %.0f m of each other, both under %.0f knots, for %s, from %s".formatted(
                MEET_M, MEET_KN, duration(time), Times.span(start, end))));
        factors.add(new Factor("closest", "%s apart at the closest".formatted(distance(minM / 1000))));
        if ("tanker".equals(ka) || "tanker".equals(kb)) {
            confidence += 0.1;
            factors.add(new Factor("kind", "A tanker is involved: oil is the cargo most often moved ship to ship to hide where it came from"));
        }
        if (FISHING.contains(Objects.requireNonNullElse(ka, "")) && FISHING.contains(Objects.requireNonNullElse(kb, ""))) {
            confidence -= 0.15;
            factors.add(new Factor("kind", "Two fishing boats: they often work together"));
        }
        factors.add(new Factor("caution", "Ship-to-ship transfers are often legal, in approved areas; check whether this is one"));
        return new Event(Kind.MEETING, a, b, name(tracks.get(a)), start, end, round6(lat), round6(lon), round(Math.min(0.85, confidence)),
                new Explanation("Met another ship at sea for %s, as for a ship-to-ship transfer".formatted(duration(time)), factors));
    }

    static java.util.Optional<Event> identity(List<AisReport> track) {
        List<String> names = track.stream().map(AisReport::name).filter(n -> n != null && !n.isBlank())
                .map(n -> n.strip().toUpperCase(Locale.ROOT)).distinct().toList();
        List<String> kinds = track.stream().map(r -> ShipTypes.describe(r.shipType())).filter(Objects::nonNull).distinct().toList();
        if (names.size() < 2 && kinds.size() < 2) {
            return java.util.Optional.empty();
        }
        List<Factor> factors = new ArrayList<>();
        if (names.size() > 1) {
            factors.add(new Factor("names", String.join(", then ", names)));
        }
        if (kinds.size() > 1) {
            factors.add(new Factor("kinds", String.join(", then ", kinds)));
        }
        factors.add(new Factor("caution", "Crews do correct mistyped names; a ship that changes identity at sea may be hiding who it is"));
        AisReport last = track.getLast();
        return java.util.Optional.of(new Event(Kind.IDENTITY_CHANGE, last.mmsi(), null, name(track), track.getFirst().at(), last.at(),
                last.lat(), last.lon(), names.size() > 1 ? 0.6 : 0.5,
                new Explanation("Broadcast %s under one MMSI".formatted(names.size() > 1 ? "%d names".formatted(names.size())
                        : "%d kinds of ship".formatted(kinds.size())), factors)));
    }

    /** Latitude, longitude and speed in knots at {@code t}, between two reports close enough in time; else null. */
    private static double[] position(List<AisReport> track, Instant t, Map<Long, Integer> cursor, long mmsi) {
        int i = cursor.getOrDefault(mmsi, 0);
        while (i + 1 < track.size() && !track.get(i + 1).at().isAfter(t)) {
            i++;
        }
        cursor.put(mmsi, i);
        AisReport a = track.get(i);
        if (a.at().isAfter(t)) {
            return null;
        }
        if (a.at().equals(t) || i + 1 == track.size()) {
            return Duration.between(a.at(), t).compareTo(MAX_INTERPOLATE) <= 0 ? new double[] {a.lat(), a.lon(), speed(track, i)} : null;
        }
        AisReport b = track.get(i + 1);
        Duration span = Duration.between(a.at(), b.at());
        if (span.compareTo(MAX_INTERPOLATE) > 0) {
            return null;
        }
        double f = (double) Duration.between(a.at(), t).toMillis() / Math.max(1, span.toMillis());
        return new double[] {a.lat() + f * (b.lat() - a.lat()), a.lon() + f * (b.lon() - a.lon()), speed(track, i)};
    }

    /** The reported speed, or the speed between this report and the next. */
    private static double knots(AisReport r) {
        return r.sogKn() == null ? 0 : r.sogKn();
    }

    private static double speed(List<AisReport> track, int i) {
        AisReport a = track.get(i);
        if (a.sogKn() != null) {
            return a.sogKn();
        }
        if (i + 1 >= track.size()) {
            return 0;
        }
        AisReport b = track.get(i + 1);
        double hours = Math.max(1.0 / 3600, Duration.between(a.at(), b.at()).toMillis() / 3.6e6);
        return km(a.lat(), a.lon(), b.lat(), b.lon()) * 1000 / KN / 3600 / hours;
    }

    private static boolean slow(List<AisReport> track, int i) {
        return speed(track, i) < LOITER_KN;
    }

    static boolean atSea(AisReport r, LandMask land) {
        return atSea(r.lat(), r.lon(), land);
    }

    /** Not on land, and no land within {@link #AT_SEA_KM} in 16 directions. */
    static boolean atSea(double lat, double lon, LandMask land) {
        if (land.isLand(lat, lon)) {
            return false;
        }
        for (double r : new double[] {AT_SEA_KM / 2, AT_SEA_KM}) {
            for (int k = 0; k < 16; k++) {
                double bearing = Math.toRadians(k * 22.5);
                double dLat = r * Math.cos(bearing) / 111.195;
                double dLon = r * Math.sin(bearing) / (111.195 * Math.cos(Math.toRadians(lat)));
                if (land.isLand(lat + dLat, lon + dLon)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static long cell(double lat, double lon, double cellDeg) {
        return (long) Math.floor(lat / cellDeg) * 1_000_000L + (long) Math.floor(lon / cellDeg);
    }

    static String kind(List<AisReport> track) {
        for (int i = track.size() - 1; i >= 0; i--) {
            String k = ShipTypes.describe(track.get(i).shipType());
            if (k != null) {
                return k;
            }
        }
        return null;
    }

    static String name(List<AisReport> track) {
        for (int i = track.size() - 1; i >= 0; i--) {
            String n = track.get(i).name();
            if (n != null && !n.isBlank()) {
                return n.strip();
            }
        }
        return null;
    }

    private static String who(long mmsi, List<AisReport> track, String kind) {
        String name = name(track);
        return "%s%s (MMSI %d)".formatted(name == null ? "unnamed ship" : name, kind == null ? "" : ", " + kind, mmsi);
    }

    private static String place(AisReport r) {
        return String.format(Locale.ROOT, "%.4f, %.4f at %s UTC%s", r.lat(), r.lon(), r.at(),
                r.sogKn() == null ? "" : String.format(Locale.ROOT, ", %.1f knots", r.sogKn()));
    }

    static double km(double lat1, double lon1, double lat2, double lon2) {
        double p1 = Math.toRadians(lat1);
        double p2 = Math.toRadians(lat2);
        double dp = p2 - p1;
        double dl = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * 6371.0088 * Math.asin(Math.min(1, Math.sqrt(a)));
    }

    static String distance(double km) {
        return km < 1 ? "%d m".formatted(Math.round(km * 100) * 10) : String.format(Locale.ROOT, "%.1f km", km);
    }

    static String duration(Duration d) {
        long minutes = d.toMinutes();
        return minutes < 60 ? "%d min".formatted(minutes)
                : minutes % 60 == 0 ? "%d h".formatted(minutes / 60) : "%d h %d min".formatted(minutes / 60, minutes % 60);
    }

    private static double round(double v) {
        return Math.round(v * 100) / 100.0;
    }

    private static double round6(double v) {
        return Math.round(v * 1e6) / 1e6;
    }
}
