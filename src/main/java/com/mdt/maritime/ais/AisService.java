package com.mdt.maritime.ais;

import com.mdt.maritime.common.Errors;
import com.mdt.maritime.common.LandMask;
import com.mdt.maritime.detection.Detection;
import com.mdt.maritime.detection.DetectionRepository;
import com.mdt.maritime.image.SatelliteImage;
import com.mdt.maritime.image.SatelliteImageRepository;
import com.mdt.maritime.image.Sensor;
import java.io.IOException;
import java.io.InputStream;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
class AisService {

    private static final int BATCH = 2_000;
    /** Ships this far outside a picture can still move into it within the window. */
    static final double SEARCH_MARGIN_DEG = 0.2;
    private static final String INSERT = """
            insert into ais_position (mmsi, seen_at, lat, lon, sog_kn, cog_deg, heading_deg, name, ship_type, import_id)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            on conflict do nothing""";

    private final JdbcTemplate jdbc;
    private final AisImportRepository imports;
    private final SatelliteImageRepository images;
    private final DetectionRepository detections;
    private final LandMask land;
    private final ApplicationEventPublisher events;

    @Transactional
    public AisImportResponse load(String filename, InputStream in, String user) throws IOException {
        return load(filename, in, null, user);
    }

    /** Keeps only the reports inside {@code window}, e.g. around one picture from a whole day of AIS. */
    @Transactional
    public AisImportResponse load(String filename, InputStream in, AisCsv.Window window, String user) throws IOException {
        return load(filename, in, window, null, user);
    }

    /**
     * As {@link #load(String, InputStream, AisCsv.Window, String)}, keeping at most one report per ship every
     * {@code every}: receivers can hear a ship every few seconds, far more than its track needs.
     */
    @Transactional
    public AisImportResponse load(String filename, InputStream in, AisCsv.Window window, Duration every, String user)
            throws IOException {
        AisImport record = imports.saveAndFlush(new AisImport(filename == null || filename.isBlank() ? "ais.csv" : filename, user));
        var stats = new Object() {
            int stored;
            Instant first;
            Instant last;
            double minLat = 90;
            double minLon = 180;
            double maxLat = -90;
            double maxLon = -180;
            final Thinner thinner = every == null ? null : new Thinner(every);
            final Set<Long> ships = new HashSet<>();
            final List<Object[]> batch = new ArrayList<>();

            void flush() {
                for (int n : jdbc.batchUpdate(INSERT, batch)) {
                    stored += Math.max(n, 0);
                }
                batch.clear();
            }
        };
        AisCsv.Totals totals;
        try {
            totals = AisCsv.read(in, window, r -> {
                if (stats.thinner != null && !stats.thinner.keep(r.mmsi(), r.at())) {
                    return;
                }
                stats.ships.add(r.mmsi());
                stats.first = stats.first == null || r.at().isBefore(stats.first) ? r.at() : stats.first;
                stats.last = stats.last == null || r.at().isAfter(stats.last) ? r.at() : stats.last;
                stats.minLat = Math.min(stats.minLat, r.lat());
                stats.minLon = Math.min(stats.minLon, r.lon());
                stats.maxLat = Math.max(stats.maxLat, r.lat());
                stats.maxLon = Math.max(stats.maxLon, r.lon());
                stats.batch.add(new Object[] {r.mmsi(), Timestamp.from(r.at()), r.lat(), r.lon(), r.sogKn(), r.cogDeg(),
                        r.headingDeg(), r.name(), r.shipType(), record.getId()});
                if (stats.batch.size() == BATCH) {
                    stats.flush();
                }
            });
        } catch (AisCsv.Unreadable e) {
            throw Errors.badRequest(e.getMessage());
        }
        stats.flush();
        int used = totals.rows() - totals.skipped() - totals.outside();
        if (used == 0) {
            throw Errors.badRequest(window != null && totals.outside() > 0
                    ? "None of the %,d ship positions in the file is in the area and time asked for".formatted(totals.rows())
                    : "None of the %,d rows has a usable MMSI of a ship, time and position".formatted(totals.rows()));
        }
        if (window != null) {
            // The whole window was listened to, not only where ships happened to be.
            record.finish(stats.stored, totals.skipped(), stats.ships.size(), window.from(), window.to(),
                    window.minLat(), window.minLon(), window.maxLat(), window.maxLon());
        } else {
            record.finish(stats.stored, totals.skipped(), stats.ships.size(), stats.first, stats.last,
                    stats.minLat, stats.minLon, stats.maxLat, stats.maxLon);
        }
        imports.save(record);
        events.publishEvent(new AisImported(record.getId()));
        int thinned = stats.thinner == null ? 0 : stats.thinner.dropped();
        return AisImportResponse.from(record, used - thinned - stats.stored);
    }

    @Transactional(readOnly = true)
    public List<AisImportResponse> recent() {
        return imports.findTop50ByOrderByCreatedAtDesc().stream().map(i -> AisImportResponse.from(i, null)).toList();
    }

    @Transactional(readOnly = true)
    public AisMatcher.Result check(UUID imageId) {
        SatelliteImage image = images.findById(imageId).orElseThrow(() -> Errors.notFound("Image", imageId));
        return check(image);
    }

    AisMatcher.Result check(SatelliteImage image) {
        Instant at = image.getCapturedAt();
        var picture = new AisMatcher.Picture(image.getId(), at, image.getMinLon(), image.getMinLat(), image.getMaxLon(),
                image.getMaxLat(), image.getSensor() == Sensor.SAR);
        List<AisMatcher.Vessel> vessels = new ArrayList<>();
        List<AisMatcher.Hazard> hazards = new ArrayList<>();
        for (Detection d : detections.findByImageIdOrderByConfidenceDesc(image.getId())) {
            if (d.getStatus() == Detection.Status.REJECTED) {
                continue;
            }
            if (d.getLabel().equals("vessel")) {
                vessels.add(new AisMatcher.Vessel(d.getId(), d.getLat(), d.getLon()));
            } else if (d.getLabel().equals("oil_spill")) {
                hazards.add(new AisMatcher.Hazard(d.getLabel(), d.getLat(), d.getLon()));
            }
        }
        List<AisMatcher.Cover> covers = imports.overlapping(at.minus(AisMatcher.REACH), at.plus(AisMatcher.REACH)).stream()
                .map(AisImport::cover)
                .filter(c -> c.minLat() - SEARCH_MARGIN_DEG <= image.getMaxLat() && c.maxLat() + SEARCH_MARGIN_DEG >= image.getMinLat()
                        && c.minLon() - SEARCH_MARGIN_DEG <= image.getMaxLon() && c.maxLon() + SEARCH_MARGIN_DEG >= image.getMinLon())
                .toList();
        Map<Long, List<AisReport>> tracks = covers.isEmpty() ? Map.of() : tracks(image, at);
        return AisMatcher.match(picture, vessels, tracks, covers, hazards, land);
    }

    private Map<Long, List<AisReport>> tracks(SatelliteImage image, Instant at) {
        Map<Long, List<AisReport>> tracks = new LinkedHashMap<>();
        jdbc.query("""
                        select mmsi, seen_at, lat, lon, sog_kn, cog_deg, heading_deg, name, ship_type from ais_position
                        where seen_at between ? and ? and lat between ? and ? and lon between ? and ?
                        order by mmsi, seen_at""",
                rs -> {
                    AisReport r = new AisReport(rs.getLong(1), rs.getTimestamp(2).toInstant(), rs.getDouble(3), rs.getDouble(4),
                            rs.getObject(5, Double.class), rs.getObject(6, Double.class), rs.getObject(7, Double.class),
                            rs.getString(8), rs.getString(9));
                    tracks.computeIfAbsent(r.mmsi(), k -> new ArrayList<>()).add(r);
                },
                Timestamp.from(at.minus(AisMatcher.WINDOW)), Timestamp.from(at.plus(AisMatcher.WINDOW)),
                image.getMinLat() - SEARCH_MARGIN_DEG, image.getMaxLat() + SEARCH_MARGIN_DEG,
                image.getMinLon() - SEARCH_MARGIN_DEG, image.getMaxLon() + SEARCH_MARGIN_DEG);
        return tracks;
    }

    /**
     * Raises a "no AIS" alert for every dark vessel in the picture; one per vessel, however often it is checked.
     * Runs in a transaction of its own, as it is called after another one has committed.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void raiseAlerts(UUID imageId) {
        SatelliteImage image = images.findById(imageId).orElse(null);
        if (image == null) {
            return;
        }
        for (AisMatcher.VesselCheck v : check(image).vessels()) {
            if (v.verdict() == AisMatcher.Verdict.DARK) {
                detections.findById(v.detectionId()).ifPresent(d -> events.publishEvent(new DarkVesselFound(d, v.explanation())));
            }
        }
    }

    /** Pictures taken where and when the import's AIS data reaches. */
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public List<UUID> picturesCoveredBy(UUID importId) {
        AisImport i = imports.findById(importId).orElse(null);
        if (i == null || i.getFirstAt() == null) {
            return List.of();
        }
        return images.findAll().stream()
                .filter(img -> img.getCapturedAt() != null
                        && !img.getCapturedAt().isBefore(i.getFirstAt().minus(AisMatcher.REACH))
                        && !img.getCapturedAt().isAfter(i.getLastAt().plus(AisMatcher.REACH))
                        && img.getMinLat() <= i.getMaxLat() + SEARCH_MARGIN_DEG && img.getMaxLat() >= i.getMinLat() - SEARCH_MARGIN_DEG
                        && img.getMinLon() <= i.getMaxLon() + SEARCH_MARGIN_DEG && img.getMaxLon() >= i.getMinLon() - SEARCH_MARGIN_DEG)
                .map(SatelliteImage::getId)
                .toList();
    }
}
