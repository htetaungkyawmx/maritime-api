package com.mdt.maritime.vessel;

import com.mdt.maritime.ai.Explanation;
import com.mdt.maritime.ai.Explanation.Factor;
import com.mdt.maritime.vessel.TrackAnalyser.Event;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Adds what satellite pictures show to behaviour found in AIS tracks: a ship with no AIS near the path of a ship that
 * went silent, two ships side by side where AIS shows a meeting. Pictures are independent of AIS, which a ship
 * controls, so they raise or lower how sure a finding is.
 */
@Component
@RequiredArgsConstructor
class SatelliteEvidence {

    /** A ship with no AIS this close to the path of a ship that went silent may be that ship. */
    static final double PATH_KM = 10;
    static final double MEET_KM = 1;
    static final Duration SLACK = Duration.ofMinutes(30);

    private final JdbcTemplate jdbc;

    /** A ship (or ship-like object) found in a picture. {@code dark}: checked against AIS, and none was there. */
    record Sighting(UUID detectionId, UUID imageId, Instant at, String sensor, String satellite, double lat, double lon,
                    double confidence, boolean dark) {
    }

    Event add(Event e) {
        return switch (e.kind()) {
            case AIS_GAP -> gap(e);
            case MEETING -> meeting(e);
            case LOITERING -> loitering(e);
            default -> e;
        };
    }

    private Event gap(Event e) {
        // the path from where it went silent to where it was seen again; the event keeps the first point
        double[] end = endOf(e);
        List<Sighting> near = sightings(e.start(), e.end(), Math.min(e.lat(), end[0]), Math.max(e.lat(), end[0]),
                Math.min(e.lon(), end[1]), Math.max(e.lon(), end[1]), PATH_KM).stream()
                .filter(Sighting::dark)
                .filter(s -> toSegmentKm(s.lat(), s.lon(), e.lat(), e.lon(), end[0], end[1]) <= PATH_KM)
                .toList();
        if (near.isEmpty()) {
            int covering = pictures(e.start(), e.end(), e.lat(), e.lon());
            return covering == 0 ? e : with(e, 0, new Factor("satellite", "%d picture%s covered where it went silent while it was "
                    + "silent; none showed a ship without AIS near its path".formatted(covering, covering == 1 ? "" : "s")));
        }
        Sighting s = near.getFirst();
        double km = toSegmentKm(s.lat(), s.lon(), e.lat(), e.lon(), end[0], end[1]);
        return with(e, 0.15, new Factor("satellite", String.format(Locale.ROOT,
                "%s picture at %s UTC, while it was silent, shows a ship with no AIS %s from its path (%.4f, %.4f): likely this ship%s",
                s.satellite(), s.at(), TrackAnalyser.distance(km), s.lat(), s.lon(),
                near.size() > 1 ? ", and %d more such ships".formatted(near.size() - 1) : "")));
    }

    private Event meeting(Event e) {
        double d = MEET_KM / 111.195;
        List<Sighting> near = sightings(e.start().minus(SLACK), e.end().plus(SLACK), e.lat() - d, e.lat() + d, e.lon() - d, e.lon() + d, 0)
                .stream().filter(s -> TrackAnalyser.km(s.lat(), s.lon(), e.lat(), e.lon()) <= MEET_KM).toList();
        if (near.isEmpty()) {
            return e;
        }
        Sighting first = near.getFirst();
        long sameTime = near.stream().filter(s -> s.imageId().equals(first.imageId())).count();
        if (sameTime >= 2) {
            return with(e, 0.1, new Factor("satellite", "%s picture at %s UTC shows %d ships within %s of the meeting point"
                    .formatted(first.satellite(), first.at(), sameTime, TrackAnalyser.distance(MEET_KM))));
        }
        return with(e, 0.05, new Factor("satellite", "%s picture at %s UTC shows a ship at the meeting point; two ships side by "
                + "side can look like one at 10 m pixels".formatted(first.satellite(), first.at())));
    }

    private Event loitering(Event e) {
        double d = 2 / 111.195;
        List<Sighting> near = sightings(e.start(), e.end(), e.lat() - d, e.lat() + d, e.lon() - d, e.lon() + d, 0);
        if (near.isEmpty()) {
            return e;
        }
        Sighting s = near.getFirst();
        return with(e, 0.05, new Factor("satellite", "%s picture at %s UTC shows a ship there%s".formatted(s.satellite(), s.at(),
                near.stream().anyMatch(Sighting::dark) ? ", and a ship with no AIS close by" : "")));
    }

    /** Ships found in pictures taken between {@code from} and {@code to} in the box, grown by {@code marginKm}. */
    List<Sighting> sightings(Instant from, Instant to, double minLat, double maxLat, double minLon, double maxLon, double marginKm) {
        double dLat = marginKm / 111.195;
        double dLon = marginKm / (111.195 * Math.cos(Math.toRadians((minLat + maxLat) / 2)));
        return jdbc.query("""
                        select d.id, i.id, i.captured_at, i.sensor, i.provider, d.lat, d.lon, d.confidence,
                               exists (select 1 from alert a where a.detection_id = d.id and a.kind = 'DARK_VESSEL')
                        from detection d join satellite_image i on i.id = d.image_id
                        where i.captured_at between ? and ? and d.lat between ? and ? and d.lon between ? and ?
                          and d.label in ('vessel', 'unknown_object') and d.status <> 'REJECTED'
                        order by i.captured_at, d.confidence desc""",
                (rs, n) -> new Sighting(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getTimestamp(3).toInstant(),
                        rs.getString(4), satellite(rs.getString(4), rs.getString(5)), rs.getDouble(6), rs.getDouble(7),
                        rs.getDouble(8), rs.getBoolean(9)),
                Timestamp.from(from), Timestamp.from(to), minLat - dLat, maxLat + dLat, minLon - dLon, maxLon + dLon);
    }

    /** How many pictures taken in the time cover the point. */
    int pictures(Instant from, Instant to, double lat, double lon) {
        Integer n = jdbc.queryForObject("""
                        select count(*) from satellite_image
                        where captured_at between ? and ? and ? between min_lat and max_lat and ? between min_lon and max_lon""",
                Integer.class, Timestamp.from(from), Timestamp.from(to), lat, lon);
        return n == null ? 0 : n;
    }

    /** "Sentinel-1D" from the provider text, else the kind of picture. */
    static String satellite(String sensor, String provider) {
        if (provider != null) {
            int cut = provider.indexOf(" (");
            if (cut > 0) {
                return provider.substring(0, cut);
            }
        }
        return switch (sensor) {
            case "SAR" -> "A radar";
            case "THERMAL" -> "A thermal";
            default -> "An optical";
        };
    }

    /** Where the ship was seen again after an AIS gap, kept in its explanation as "seen again". */
    private static double[] endOf(Event e) {
        for (Factor f : e.explanation().factors()) {
            if (f.name().equals("seen again")) {
                String[] p = f.value().split("[, ]+");
                return new double[] {Double.parseDouble(p[0]), Double.parseDouble(p[1])};
            }
        }
        return new double[] {e.lat(), e.lon()};
    }

    private static Event with(Event e, double more, Factor factor) {
        List<Factor> factors = new ArrayList<>(e.explanation().factors());
        // before the general caution, which stays last
        int at = factors.isEmpty() || !factors.getLast().name().equals("caution") ? factors.size() : factors.size() - 1;
        factors.add(at, factor);
        double confidence = Math.round(Math.clamp(e.confidence() + more, 0.05, 0.95) * 100) / 100.0;
        return new Event(e.kind(), e.mmsi(), e.otherMmsi(), e.name(), e.start(), e.end(), e.lat(), e.lon(), confidence,
                new Explanation(e.explanation().summary(), factors));
    }

    /** Distance from a point to a segment, in km, on a local flat map; fine over tens of km. */
    static double toSegmentKm(double lat, double lon, double lat1, double lon1, double lat2, double lon2) {
        double k = 111.195;
        double c = Math.cos(Math.toRadians(lat));
        double px = (lon - lon1) * k * c;
        double py = (lat - lat1) * k;
        double bx = (lon2 - lon1) * k * c;
        double by = (lat2 - lat1) * k;
        double len2 = bx * bx + by * by;
        double t = len2 == 0 ? 0 : Math.clamp((px * bx + py * by) / len2, 0, 1);
        return Math.hypot(px - t * bx, py - t * by);
    }
}
