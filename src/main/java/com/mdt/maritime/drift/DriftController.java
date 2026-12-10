package com.mdt.maritime.drift;

import com.mdt.maritime.common.Errors;
import com.mdt.maritime.common.GeoJson.Feature;
import com.mdt.maritime.common.GeoJson.FeatureCollection;
import com.mdt.maritime.common.GeoJson.Geometry;
import com.mdt.maritime.common.Kml;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestParam;
import com.mdt.maritime.detection.Detection;
import com.mdt.maritime.detection.DetectionRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/detections/{id}/drift")
@RequiredArgsConstructor
class DriftController {

    private final DetectionRepository detections;
    private final DriftPredictionRepository predictions;
    private final DriftService drift;

    /** Leave out all four wind and current values to have them looked up hour by hour. */
    record DriftRequest(@NotNull @Min(1) @Max(72) Integer hours,
                        @DecimalMin("0") @DecimalMax("100") Double windSpeedMps,
                        @DecimalMin("0") @DecimalMax("360") Double windFromDeg,
                        @DecimalMin("0") @DecimalMax("10") Double currentSpeedMps,
                        @DecimalMin("0") @DecimalMax("360") Double currentTowardDeg) {

        Conditions enteredOrNull() {
            long given = Stream.of(windSpeedMps, windFromDeg, currentSpeedMps, currentTowardDeg)
                    .filter(Objects::nonNull).count();
            if (given == 0) {
                return null;
            }
            if (given < 4) {
                throw Errors.badRequest("Give all four wind and current values, or none to look them up");
            }
            return new Conditions(windSpeedMps, windFromDeg, currentSpeedMps, currentTowardDeg);
        }
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    DriftResponse predict(@PathVariable UUID id, @Valid @RequestBody DriftRequest body) {
        Detection d = detections.findById(id).orElseThrow(() -> Errors.notFound("Detection", id));
        Conditions entered = body.enteredOrNull();
        DriftService.Outcome outcome;
        try {
            outcome = drift.predict(d.getLabel(), d.getLat(), d.getLon(), d.getConfidence(), d.getCapturedAt(),
                    body.hours(), entered);
        } catch (WeatherSource.Unavailable e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    e.getMessage() + ". Enter wind and current by hand instead.");
        }
        return DriftResponse.from(predictions.save(new DriftPrediction(d, body.hours(), outcome.source(), outcome.result(), outcome.spread())));
    }

    @GetMapping
    List<DriftResponse> history(@PathVariable UUID id) {
        if (!detections.existsById(id)) {
            throw Errors.notFound("Detection", id);
        }
        return predictions.findByDetectionIdInOrderByCreatedAtDesc(List.of(id)).stream().map(DriftResponse::from).toList();
    }

    /**
     * A search plan for one hour of a prediction (default: its last hour), as JSON, GeoJSON or KML for SAR planning
     * tools. {@code factor} widens a later search: R = factor × E.
     */
    @GetMapping("/{driftId}/search-area")
    ResponseEntity<?> searchArea(@PathVariable UUID id, @PathVariable UUID driftId, @RequestParam(required = false) Integer hour,
                                 @RequestParam(required = false) @DecimalMin("0.5") @DecimalMax("5") Double factor,
                                 @RequestParam(defaultValue = "json") String format) {
        DriftPrediction p = predictions.findById(driftId).filter(d -> d.getDetectionId().equals(id))
                .orElseThrow(() -> Errors.notFound("Drift prediction", driftId));
        SearchArea.Plan plan = SearchArea.plan(p, hour == null ? p.getHours() : hour, factor);
        String name = "search-area-%s-h%d".formatted(driftId.toString().substring(0, 8), plan.hour());
        return switch (format.toLowerCase(Locale.ROOT)) {
            case "json" -> ResponseEntity.ok(plan);
            case "geojson" -> ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + ".geojson\"")
                    .contentType(org.springframework.http.MediaType.parseMediaType("application/geo+json"))
                    .body(geoJson(p, plan));
            case "kml" -> ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + ".kml\"")
                    .contentType(org.springframework.http.MediaType.parseMediaType(Kml.MEDIA_TYPE))
                    .body(kml(p, plan));
            default -> throw Errors.badRequest("format must be json, geojson or kml");
        };
    }

    private static FeatureCollection<Map<String, Object>> geoJson(DriftPrediction p, SearchArea.Plan plan) {
        List<Feature<Map<String, Object>>> features = new ArrayList<>();
        features.add(new Feature<>(null, Geometry.point(plan.datumLat(), plan.datumLon()), Map.of("name", "Datum", "time",
                plan.time().toString(), "summary", plan.explanation().summary())));
        features.add(new Feature<>(null, Geometry.line(p.getPath().subList(0, plan.hour() + 1).stream()
                .map(s -> List.of(s.lon(), s.lat())).toList()), Map.of("name", "Drift")));
        features.add(new Feature<>(null, new Geometry("Polygon", List.of(plan.square())), Map.of("name", "IAMSAR search square",
                "radiusNm", plan.radiusNm(), "eNm", plan.eNm(), "factor", plan.factor(), "pattern", plan.pattern())));
        if (plan.rectangle() != null) {
            features.add(new Feature<>(null, new Geometry("Polygon", List.of(plan.rectangle())), Map.of("name",
                    "Nine tenths of the runs", "lengthNm", plan.rectangleLengthNm(), "widthNm", plan.rectangleWidthNm())));
        }
        zones(p, plan.hour()).ifPresent(z -> {
            features.add(new Feature<>(null, new Geometry("MultiPolygon", z.zone90().stream().map(List::of).toList()),
                    Map.of("name", "90% of the runs", "areaKm2", z.area90Km2())));
            features.add(new Feature<>(null, new Geometry("MultiPolygon", z.zone50().stream().map(List::of).toList()),
                    Map.of("name", "50% of the runs", "areaKm2", z.area50Km2())));
        });
        return new FeatureCollection<>(features);
    }

    private static String kml(DriftPrediction p, SearchArea.Plan plan) {
        String why = plan.explanation().factors().stream().map(f -> f.name() + ": " + f.value())
                .reduce((a, b) -> a + "\n" + b).orElse("");
        Kml k = new Kml("Search area " + com.mdt.maritime.common.Times.utc(plan.time()), plan.explanation().summary() + "\n" + why)
                .style("datum", "ff3d7aff", 2, null)
                .style("drift", "ffffc85c", 3, null)
                .style("square", "ff20b0ff", 3, "2620b0ff")
                .style("runs", "ffffffff", 2, "1affffff")
                .point("Datum", plan.explanation().summary(), "datum", plan.datumLat(), plan.datumLon())
                .line("Drift", "Most likely path from where it was seen", "drift", p.getPath().subList(0, plan.hour() + 1).stream()
                        .map(s -> List.of(s.lon(), s.lat())).toList())
                .polygon("IAMSAR search square", plan.pattern(), "square", List.of(plan.square()));
        if (plan.rectangle() != null) {
            k.polygon("Nine tenths of the runs", "%.1f × %.1f NM".formatted(plan.rectangleLengthNm(), plan.rectangleWidthNm()),
                    "runs", List.of(plan.rectangle()));
        }
        zones(p, plan.hour()).ifPresent(z -> {
            k.folder("Where the runs are");
            z.zone90().forEach(ring -> k.polygon("90% of the runs", null, "runs", List.of(ring)));
            z.zone50().forEach(ring -> k.polygon("50% of the runs", null, "runs", List.of(ring)));
            k.endFolder();
        });
        return k.build();
    }

    private static java.util.Optional<Spread.Hour> zones(DriftPrediction p, int hour) {
        return p.getSpread() == null ? java.util.Optional.empty()
                : p.getSpread().hours().stream().filter(z -> z.hour() == hour).findFirst();
    }
}
