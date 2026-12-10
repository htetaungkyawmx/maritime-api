package com.mdt.maritime.vessel;

import com.mdt.maritime.common.BoundingBox;
import com.mdt.maritime.common.Kml;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import lombok.RequiredArgsConstructor;

/**
 * Ships' past activity from AIS and satellite pictures, and behaviour worth a second look. Without {@code from} and
 * {@code to}: the time the loaded AIS covers, at most 31 days.
 */
@RestController
@RequestMapping("/api/v1/vessels")
@RequiredArgsConstructor
class VesselController {

    private final VesselService vessels;

    record AnalysisRequest(Instant from, Instant to, Double minLon, Double minLat, Double maxLon, Double maxLat) {
        BoundingBox area() {
            return minLon == null || minLat == null || maxLon == null || maxLat == null ? null
                    : new BoundingBox(minLon, minLat, maxLon, maxLat);
        }
    }

    @GetMapping
    List<VesselService.VesselSummary> list(@RequestParam(required = false) Instant from, @RequestParam(required = false) Instant to,
                                           @RequestParam(required = false) String bbox) {
        return vessels.vessels(from, to, bbox == null ? null : BoundingBox.parse(bbox));
    }

    @PostMapping("/analyses")
    VesselService.Analysis analyse(@RequestBody(required = false) AnalysisRequest body) {
        AnalysisRequest r = body == null ? new AnalysisRequest(null, null, null, null, null, null) : body;
        return vessels.analyse(r.from(), r.to(), r.area());
    }

    @GetMapping("/events")
    List<VesselService.EventResponse> events(@RequestParam(required = false) Instant from, @RequestParam(required = false) Instant to,
                                             @RequestParam(defaultValue = "0") double minConfidence) {
        return vessels.events(from, to, minConfidence);
    }

    /** Raises an alert for a finding an analyst judges worth one, even below the confidence that raises one by itself. */
    @PostMapping("/events/{id}/alert")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void alert(@PathVariable UUID id) {
        vessels.raiseAlert(id);
    }

    @GetMapping("/{mmsi}")
    VesselService.History history(@PathVariable long mmsi, @RequestParam(required = false) Instant from,
                                  @RequestParam(required = false) Instant to) {
        return vessels.history(mmsi, from, to);
    }

    /** One ship's past as KML: its track, its findings and the satellite pictures that show it or not. */
    @GetMapping("/{mmsi}/track.kml")
    ResponseEntity<String> kml(@PathVariable long mmsi, @RequestParam(required = false) Instant from,
                               @RequestParam(required = false) Instant to) {
        VesselService.History h = vessels.history(mmsi, from, to);
        String who = (h.name() == null ? "Unnamed ship" : h.name()) + " (MMSI " + mmsi + ")";
        Kml k = new Kml(who, "%s%d AIS reports%s".formatted(h.kind() == null ? "" : h.kind() + ". ",
                h.reports(), h.first() == null ? "" : ", " + com.mdt.maritime.common.Times.span(h.first(), h.last())))
                .style("track", "ffffd47f", 3, null)
                .style("event", "ff20b0ff", 2, null)
                .style("seen", "ff7de35b", 2, null)
                .style("notseen", "ff6d4dff", 2, null)
                .line("AIS track", null, "track", h.track().stream().map(p -> List.of(p.lon(), p.lat())).toList());
        k.folder("Worth a second look");
        for (VesselService.EventResponse e : h.events()) {
            StringBuilder why = new StringBuilder(e.explanation().summary());
            e.explanation().factors().forEach(f -> why.append('\n').append(f.name()).append(": ").append(f.value()));
            k.point("%s %.0f%%".formatted(e.kind().replace('_', ' ').toLowerCase(java.util.Locale.ROOT), 100 * e.confidence()),
                    why.toString(), "event", e.lat(), e.lon());
        }
        k.endFolder().folder("Satellite pictures");
        for (VesselService.Sighting s : h.sightings()) {
            k.point("%s %s".formatted(s.satellite(), s.capturedAt()), s.note(), s.status().equals("SEEN") ? "seen" : "notseen",
                    s.aisLat(), s.aisLon());
        }
        k.endFolder();
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"ship-" + mmsi + ".kml\"")
                .contentType(MediaType.parseMediaType(Kml.MEDIA_TYPE)).body(k.build());
    }
}
