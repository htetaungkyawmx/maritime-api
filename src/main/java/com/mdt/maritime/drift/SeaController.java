package com.mdt.maritime.drift;

import com.mdt.maritime.common.Errors;
import com.mdt.maritime.detection.Detection;
import com.mdt.maritime.detection.DetectionRepository;
import com.mdt.maritime.drift.WeatherSource.Place;
import com.mdt.maritime.drift.WeatherSource.SeaState;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/detections/{id}/sea")
@RequiredArgsConstructor
class SeaController {

    /** Forecasts change a few times a day; asking again sooner only loads the free service. */
    private static final Duration KEEP = Duration.ofMinutes(30);
    private static final int MAX_KEPT = 500;

    private final DetectionRepository detections;
    private final WeatherSource weather;
    private final Map<String, Kept> kept = new ConcurrentHashMap<>();

    private record Kept(SeaState state, Instant at) {
    }

    /**
     * Wind, waves, current and temperatures where the object was seen.
     *
     * @param at an ISO time such as 2026-12-09T02:00:00Z, or "now"; by default the time the picture was taken
     */
    @GetMapping
    SeaState sea(@PathVariable UUID id, @RequestParam(required = false) String at) {
        Detection d = detections.findById(id).orElseThrow(() -> Errors.notFound("Detection", id));
        Instant when = when(at, d.getCapturedAt());
        String key = String.format(Locale.ROOT, "%.3f,%.3f,%d", d.getLat(), d.getLon(), when.getEpochSecond() / 3600);
        Kept old = kept.get(key);
        if (old != null && old.at().plus(KEEP).isAfter(Instant.now())) {
            return old.state();
        }
        SeaState state;
        try {
            state = weather.seaState(new Place(d.getLat(), d.getLon()), when);
        } catch (WeatherSource.Unavailable e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
        }
        if (kept.size() >= MAX_KEPT) {
            kept.clear();
        }
        kept.put(key, new Kept(state, Instant.now()));
        return state;
    }

    private static Instant when(String at, Instant seen) {
        if (at == null || at.isBlank()) {
            return seen;
        }
        if (at.equals("now")) {
            return Instant.now();
        }
        try {
            return Instant.parse(at);
        } catch (DateTimeParseException e) {
            throw Errors.badRequest("at must be an ISO time such as 2026-12-09T02:00:00Z, or now");
        }
    }
}
