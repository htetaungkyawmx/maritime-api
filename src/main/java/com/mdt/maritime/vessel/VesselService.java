package com.mdt.maritime.vessel;

import com.mdt.maritime.ai.Explanation;
import com.mdt.maritime.ais.AisReport;
import com.mdt.maritime.ais.ShipTypes;
import com.mdt.maritime.common.BoundingBox;
import com.mdt.maritime.common.Errors;
import com.mdt.maritime.common.LandMask;
import com.mdt.maritime.vessel.TrackAnalyser.Event;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Ships' past activity from their AIS tracks and the satellite pictures that show them, and behaviour worth a second
 * look (see {@link TrackAnalyser}), stored as events and raised as alerts when sure enough.
 */
@Service
@RequiredArgsConstructor
public class VesselService {

    static final int MAX_REPORTS = 3_000_000;
    static final Duration MAX_SPAN = Duration.ofDays(31);
    static final int MAX_TRACK_POINTS = 3000;
    /** A ship in a picture this close to where its AIS put it at that moment is taken to be it. */
    static final double SEEN_M = 500;
    private static final Duration INTERPOLATE = Duration.ofMinutes(30);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcTemplate jdbc;
    private final VesselEventRepository events;
    private final SatelliteEvidence evidence;
    private final LandMask land;
    private final Ports ports;
    private final ApplicationEventPublisher publisher;

    public record Analysis(int ships, int reports, Map<String, Integer> found, int added, Instant from, Instant to) {
    }

    public record EventResponse(UUID id, String kind, long mmsi, Long otherMmsi, String name, Instant startedAt, Instant endedAt,
                                double lat, double lon, double confidence, Explanation explanation) {
        static EventResponse from(VesselEvent e) {
            return new EventResponse(e.getId(), e.getKind().name(), e.getMmsi(), e.getOtherMmsi(), e.getName(), e.getStartedAt(),
                    e.getEndedAt(), e.getLat(), e.getLon(), e.getConfidence(), e.getExplanation());
        }
    }

    /** @param risk how strongly its behaviour calls for a closer look, see {@link RiskScore} */
    public record VesselSummary(long mmsi, String name, String kind, int reports, Instant first, Instant last, int events,
                                double risk, String level) {
    }

    /** @param sogKn speed over ground, if the ship said */
    public record Point(double lon, double lat, Instant at, Double sogKn) {
    }

    /**
     * A picture taken while the ship was in it. SEEN: a ship was found where AIS put it. NOT_SEEN: the picture shows no
     * ship there.
     */
    public record Sighting(UUID imageId, Instant capturedAt, String satellite, String sensor, String status, UUID detectionId,
                           Double metres, double aisLat, double aisLon, String note) {
    }

    public record Entry(Instant at, String what, String text) {
    }

    /**
     * @param risk how strongly its behaviour calls for a closer look, and why
     * @param summary a written account of all of it, for an analyst's report
     * @param alerted the findings an alert has been raised for
     */
    public record History(long mmsi, String name, String kind, int reports, Instant first, Instant last, List<Point> track,
                          List<EventResponse> events, List<PortCalls.Call> portCalls, List<Sighting> sightings,
                          List<Entry> timeline, RiskScore.Risk risk, String summary, List<UUID> alerted) {
    }

    /** Finds behaviour in all AIS reports in the time and area; stores what is new and raises alerts. */
    @Transactional
    public Analysis analyse(Instant from, Instant to, BoundingBox area) {
        Instant[] range = range(from, to);
        Map<Long, List<AisReport>> tracks = tracks(range[0], range[1], area, null);
        int reports = tracks.values().stream().mapToInt(List::size).sum();
        List<Event> found = TrackAnalyser.analyse(tracks, land, listened(range[0], range[1])).stream().map(evidence::add).toList();
        Map<String, Integer> byKind = new TreeMap<>();
        int added = 0;
        for (Event e : found) {
            byKind.merge(e.kind().name(), 1, Integer::sum);
            Stored stored = store(e);
            if (stored.added()) {
                added++;
            }
            // also when checked again: an open alert about it then says what this check found
            publisher.publishEvent(new SuspiciousBehaviour(events.findById(stored.id()).orElseThrow()));
        }
        return new Analysis(tracks.size(), reports, byKind, added, range[0], range[1]);
    }

    /** Where and when the AIS files loaded were received, for the time asked about. */
    private TrackAnalyser.Listened listened(Instant from, Instant to) {
        List<TrackAnalyser.Area> areas = jdbc.query("""
                select first_at, last_at, min_lat, min_lon, max_lat, max_lon from ais_import
                where first_at is not null and first_at <= ? and last_at >= ?""",
                (rs, n) -> new TrackAnalyser.Area(rs.getTimestamp(1).toInstant(), rs.getTimestamp(2).toInstant(), rs.getDouble(3),
                        rs.getDouble(4), rs.getDouble(5), rs.getDouble(6)),
                Timestamp.from(to), Timestamp.from(from));
        return TrackAnalyser.Listened.of(areas);
    }

    /** After AIS is loaded: the whole time it covers, a little either side so that gaps across files show. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Analysis analyseImport(UUID importId) {
        Map<String, Object> row = jdbc.queryForMap("select first_at, last_at from ais_import where id = ?", importId);
        if (row.get("first_at") == null) {
            return new Analysis(0, 0, Map.of(), 0, null, null);
        }
        Instant first = ((Timestamp) row.get("first_at")).toInstant().minus(TrackAnalyser.GAP.multipliedBy(3));
        Instant last = ((Timestamp) row.get("last_at")).toInstant().plus(TrackAnalyser.GAP.multipliedBy(3));
        if (Duration.between(first, last).compareTo(MAX_SPAN) > 0) {
            first = last.minus(MAX_SPAN);
        }
        return analyse(first, last, null);
    }

    @Transactional(readOnly = true)
    public List<EventResponse> events(Instant from, Instant to, double minConfidence) {
        Instant[] range = range(from, to);
        return events.between(range[0], range[1], minConfidence).stream().map(EventResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public List<VesselSummary> vessels(Instant from, Instant to, BoundingBox area) {
        Instant[] range = range(from, to);
        StringBuilder sql = new StringBuilder("""
                select p.mmsi, max(p.name), max(p.ship_type), count(*), min(p.seen_at), max(p.seen_at),
                       (select count(*) from vessel_event e where (e.mmsi = p.mmsi or e.other_mmsi = p.mmsi)
                            and e.ended_at >= ? and e.started_at <= ?)
                from ais_position p where p.seen_at between ? and ?""");
        List<Object> args = new ArrayList<>(List.of(Timestamp.from(range[0]), Timestamp.from(range[1]),
                Timestamp.from(range[0]), Timestamp.from(range[1])));
        if (area != null) {
            sql.append(" and p.lat between ? and ? and p.lon between ? and ?");
            args.addAll(List.of(area.minLat(), area.maxLat(), area.minLon(), area.maxLon()));
        }
        sql.append(" group by p.mmsi order by 7 desc, 4 desc limit 500");
        Map<Long, List<EventResponse>> byShip = new java.util.HashMap<>();
        for (VesselEvent e : events.between(range[0], range[1], 0)) {
            byShip.computeIfAbsent(e.getMmsi(), k -> new ArrayList<>()).add(EventResponse.from(e));
            if (e.getOtherMmsi() != null) {
                byShip.computeIfAbsent(e.getOtherMmsi(), k -> new ArrayList<>()).add(EventResponse.from(e));
            }
        }
        List<VesselSummary> ships = new ArrayList<>(jdbc.query(sql.toString(), (rs, n) -> {
            RiskScore.Risk risk = RiskScore.of(byShip.getOrDefault(rs.getLong(1), List.of()));
            return new VesselSummary(rs.getLong(1), rs.getString(2), ShipTypes.describe(rs.getString(3)), rs.getInt(4),
                    rs.getTimestamp(5).toInstant(), rs.getTimestamp(6).toInstant(), rs.getInt(7), risk.score(), risk.level());
        }, args.toArray()));
        // most worth a look first
        ships.sort(Comparator.comparingDouble(VesselSummary::risk).reversed().thenComparing(Comparator.comparingInt(VesselSummary::events).reversed())
                .thenComparing(Comparator.comparingInt(VesselSummary::reports).reversed()));
        return ships;
    }

    /** Raises an alert for a finding, sure enough or not: an analyst's judgement. Nothing happens if one exists. */
    @Transactional
    public void raiseAlert(UUID eventId) {
        VesselEvent e = events.findById(eventId).orElseThrow(() -> Errors.notFound("Finding", eventId));
        publisher.publishEvent(new AlertWanted(e));
    }

    /** One ship's past: its track, what it did that is worth a look, and the pictures that show it. */
    @Transactional(readOnly = true)
    public History history(long mmsi, Instant from, Instant to) {
        Instant[] range = range(from, to);
        List<AisReport> track = tracks(range[0], range[1], null, mmsi).getOrDefault(mmsi, List.of());
        if (track.isEmpty()) {
            throw Errors.notFound("AIS reports of ship", mmsi);
        }
        List<EventResponse> found = events.forShip(mmsi, range[0], range[1]).stream().map(EventResponse::from).toList();
        List<Sighting> sightings = sightings(track);
        String name = TrackAnalyser.name(track);
        String kind = TrackAnalyser.kind(track);

        List<Entry> timeline = new ArrayList<>();
        AisReport first = track.getFirst();
        AisReport last = track.getLast();
        timeline.add(new Entry(first.at(), "AIS", String.format(Locale.ROOT, "First AIS report in this period, at %.4f, %.4f%s",
                first.lat(), first.lon(), speed(first))));
        Map<Long, String> others = others(mmsi, found, range[0], range[1]);
        List<PortCalls.Call> calls = PortCalls.find(track, land, ports);
        for (PortCalls.Call c : calls) {
            timeline.add(new Entry(c.arrived(), "PORT_CALL", c.describe()));
        }
        for (EventResponse e : found) {
            timeline.add(new Entry(e.startedAt(), e.kind(), "%s (%.0f%%)%s".formatted(e.explanation().summary(), 100 * e.confidence(),
                    e.otherMmsi() == null ? "" : ", with " + others.get(Briefing.other(mmsi, e)))));
        }
        for (Sighting s : sightings) {
            timeline.add(new Entry(s.capturedAt(), s.status(), s.note()));
        }
        timeline.add(new Entry(last.at(), "AIS", String.format(Locale.ROOT, "Last AIS report in this period, at %.4f, %.4f%s",
                last.lat(), last.lon(), speed(last))));
        timeline.sort(Comparator.comparing(Entry::at));
        RiskScore.Risk risk = RiskScore.of(found);
        String summary = Briefing.of(mmsi, name, kind, track.size(), first.at(), last.at(), found, others, calls, sightings, risk);
        List<UUID> alerted = found.isEmpty() ? List.of() : jdbc.queryForList(
                "select event_id from alert where event_id in (" + "?,".repeat(found.size() - 1) + "?)", UUID.class,
                found.stream().map(EventResponse::id).toArray());
        return new History(mmsi, name, kind, track.size(), first.at(), last.at(), thin(track), found, calls, sightings, timeline,
                risk, summary, alerted);
    }

    private List<Sighting> sightings(List<AisReport> track) {
        Instant from = track.getFirst().at().minus(INTERPOLATE);
        Instant to = track.getLast().at().plus(INTERPOLATE);
        record Picture(UUID id, Instant at, String sensor, String provider, double minLon, double minLat, double maxLon, double maxLat) {
        }
        List<Picture> pictures = jdbc.query("""
                        select id, captured_at, sensor, provider, min_lon, min_lat, max_lon, max_lat from satellite_image
                        where captured_at between ? and ? order by captured_at""",
                (rs, n) -> new Picture(rs.getObject(1, UUID.class), rs.getTimestamp(2).toInstant(), rs.getString(3), rs.getString(4),
                        rs.getDouble(5), rs.getDouble(6), rs.getDouble(7), rs.getDouble(8)),
                Timestamp.from(from), Timestamp.from(to));
        List<Sighting> out = new ArrayList<>();
        for (Picture p : pictures) {
            double[] at = at(track, p.at());
            if (at == null || at[0] < p.minLat() || at[0] > p.maxLat() || at[1] < p.minLon() || at[1] > p.maxLon()) {
                continue;
            }
            String satellite = SatelliteEvidence.satellite(p.sensor(), p.provider());
            double d = SEEN_M / 1000 / 111.195;
            SatelliteEvidence.Sighting best = evidence.sightings(p.at(), p.at(), at[0] - d, at[0] + d, at[1] - d * 2, at[1] + d * 2, 0)
                    .stream().filter(s -> s.imageId().equals(p.id()))
                    .min(Comparator.comparingDouble(s -> TrackAnalyser.km(s.lat(), s.lon(), at[0], at[1])))
                    .filter(s -> TrackAnalyser.km(s.lat(), s.lon(), at[0], at[1]) * 1000 <= SEEN_M).orElse(null);
            if (best != null) {
                double m = TrackAnalyser.km(best.lat(), best.lon(), at[0], at[1]) * 1000;
                out.add(new Sighting(p.id(), p.at(), satellite, p.sensor(), "SEEN", best.detectionId(), (double) Math.round(m),
                        at[0], at[1], "%s picture shows it %d m from where its AIS put it (%.0f%% sure it is a ship)".formatted(
                        satellite, Math.round(m), 100 * best.confidence())));
            } else {
                out.add(new Sighting(p.id(), p.at(), satellite, p.sensor(), "NOT_SEEN", null, null, at[0], at[1],
                        "%s picture shows no ship within %.0f m of where its AIS put it: %s".formatted(satellite, SEEN_M,
                                switch (p.sensor()) {
                                    case "SAR" -> "small boats may not show, but a large ship missing suggests its AIS position is false";
                                    case "EO" -> "cloud may hide it, or its AIS position may be false";
                                    default -> "thermal pictures show only large or warm ships";
                                })));
            }
        }
        return out;
    }

    /** Where the ship was at {@code t}, between reports at most 30 minutes from it; else null. */
    static double[] at(List<AisReport> track, Instant t) {
        AisReport before = null;
        AisReport after = null;
        for (AisReport r : track) {
            if (!r.at().isAfter(t)) {
                before = r;
            } else {
                after = r;
                break;
            }
        }
        if (before != null && after != null && Duration.between(before.at(), after.at()).compareTo(INTERPOLATE.multipliedBy(2)) <= 0) {
            double f = (double) Duration.between(before.at(), t).toMillis() / Math.max(1, Duration.between(before.at(), after.at()).toMillis());
            return new double[] {before.lat() + f * (after.lat() - before.lat()), before.lon() + f * (after.lon() - before.lon())};
        }
        AisReport near = before != null && Duration.between(before.at(), t).compareTo(INTERPOLATE) <= 0 ? before
                : after != null && Duration.between(t, after.at()).compareTo(INTERPOLATE) <= 0 ? after : null;
        return near == null ? null : new double[] {near.lat(), near.lon()};
    }

    /** The other ship of each meeting, by its AIS name where it gave one: "AMAK SWAN (MMSI 219355000)". */
    private Map<Long, String> others(long mmsi, List<EventResponse> found, Instant from, Instant to) {
        Map<Long, String> out = new LinkedHashMap<>();
        for (EventResponse e : found) {
            if (e.otherMmsi() != null) {
                out.computeIfAbsent(Briefing.other(mmsi, e), other -> {
                    String name = jdbc.queryForObject("select max(name) from ais_position where mmsi = ? and seen_at between ? and ?",
                            String.class, other, Timestamp.from(from), Timestamp.from(to));
                    return name == null || name.isBlank() ? "MMSI %d".formatted(other) : "%s (MMSI %d)".formatted(name, other);
                });
            }
        }
        return out;
    }

    private Map<Long, List<AisReport>> tracks(Instant from, Instant to, BoundingBox area, Long mmsi) {
        StringBuilder sql = new StringBuilder("""
                select mmsi, seen_at, lat, lon, sog_kn, cog_deg, heading_deg, name, ship_type from ais_position
                where seen_at between ? and ?""");
        List<Object> args = new ArrayList<>(List.of(Timestamp.from(from), Timestamp.from(to)));
        if (area != null) {
            sql.append(" and lat between ? and ? and lon between ? and ?");
            args.addAll(List.of(area.minLat(), area.maxLat(), area.minLon(), area.maxLon()));
        }
        if (mmsi != null) {
            sql.append(" and mmsi = ?");
            args.add(mmsi);
        }
        sql.append(" order by mmsi, seen_at limit ").append(MAX_REPORTS + 1);
        Map<Long, List<AisReport>> tracks = new LinkedHashMap<>();
        int[] n = {0};
        jdbc.query(sql.toString(), rs -> {
            n[0]++;
            AisReport r = new AisReport(rs.getLong(1), rs.getTimestamp(2).toInstant(), rs.getDouble(3), rs.getDouble(4),
                    rs.getObject(5, Double.class), rs.getObject(6, Double.class), rs.getObject(7, Double.class),
                    rs.getString(8), rs.getString(9));
            tracks.computeIfAbsent(r.mmsi(), k -> new ArrayList<>()).add(r);
        }, args.toArray());
        if (n[0] > MAX_REPORTS) {
            throw Errors.badRequest("More than %,d AIS reports in that time and area: choose a shorter time or a smaller area"
                    .formatted(MAX_REPORTS));
        }
        return tracks;
    }

    private record Stored(UUID id, boolean added) {
    }

    /**
     * Stores a new event. If the same one (kind, ship, start) is already stored, that one is brought up to date
     * instead, so checking again after the rules or their wording change shows the new result, not a second event.
     */
    private Stored store(Event e) {
        return jdbc.queryForObject("""
                        insert into vessel_event (id, kind, mmsi, other_mmsi, name, started_at, ended_at, lat, lon, confidence,
                                                  explanation, created_at)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), now())
                        on conflict (kind, mmsi, started_at, coalesce(other_mmsi, 0)) do update
                            set name = excluded.name, ended_at = excluded.ended_at, lat = excluded.lat, lon = excluded.lon,
                                confidence = excluded.confidence, explanation = excluded.explanation
                        returning id, xmax = 0 as added""",
                (rs, n) -> new Stored(rs.getObject("id", UUID.class), rs.getBoolean("added")),
                UUID.randomUUID(), e.kind().name(), e.mmsi(), e.otherMmsi(), e.name(), Timestamp.from(e.start()), Timestamp.from(e.end()),
                e.lat(), e.lon(), e.confidence(), JSON.writeValueAsString(e.explanation()));
    }

    /** Without a time: everything AIS loaded covers, at most the last 31 days of it. */
    private Instant[] range(Instant from, Instant to) {
        if (from == null || to == null) {
            Map<String, Object> span = jdbc.queryForMap("select min(first_at) as f, max(last_at) as l from ais_import");
            Instant last = span.get("l") == null ? Instant.now() : ((Timestamp) span.get("l")).toInstant();
            Instant first = span.get("f") == null ? last.minus(Duration.ofDays(7)) : ((Timestamp) span.get("f")).toInstant();
            to = to == null ? last : to;
            from = from == null ? (Duration.between(first, to).compareTo(MAX_SPAN) > 0 ? to.minus(MAX_SPAN) : first) : from;
        }
        if (!from.isBefore(to)) {
            throw Errors.badRequest("from must be before to");
        }
        if (Duration.between(from, to).compareTo(MAX_SPAN) > 0) {
            throw Errors.badRequest("At most 31 days at a time");
        }
        return new Instant[] {from, to};
    }

    private static List<Point> thin(List<AisReport> track) {
        int step = Math.max(1, Math.ceilDiv(track.size(), MAX_TRACK_POINTS));
        List<Point> points = new ArrayList<>();
        for (int i = 0; i < track.size(); i += step) {
            AisReport r = track.get(i);
            points.add(new Point(r.lon(), r.lat(), r.at(), r.sogKn()));
        }
        AisReport last = track.getLast();
        if ((track.size() - 1) % step != 0) {
            points.add(new Point(last.lon(), last.lat(), last.at(), last.sogKn()));
        }
        return points;
    }

    private static String speed(AisReport r) {
        return r.sogKn() == null ? "" : String.format(Locale.ROOT, ", %.1f knots", r.sogKn());
    }
}
