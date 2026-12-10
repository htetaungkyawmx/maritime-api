package com.mdt.maritime.drift;

import com.mdt.maritime.config.MaritimeProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Hourly wind (weather model) and ocean current (Météo-France SMOC) from open-meteo.com, for many places in one request.
 * The data is CC BY 4.0, so the source text must stay visible to users.
 */
@Component
class OpenMeteo implements WeatherSource {

    static final String SOURCE = "Open-Meteo.com (CC BY 4.0); currents are Météo-France SMOC on an 8 km grid "
            + "and less reliable near coasts";

    static final String SEA_SOURCE = "Open-Meteo.com (CC BY 4.0); waves, currents and water temperature come from "
            + "marine models on grids of 5 to 25 km and are less reliable near coasts";

    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm").withZone(ZoneOffset.UTC);
    private static final Map<String, Double> TO_METRES_PER_SECOND = Map.of("m/s", 1.0, "km/h", 1 / 3.6, "kn", 0.514444, "mph", 0.44704);

    private final RestClient http;
    private final MaritimeProperties.Weather settings;
    private final JsonMapper json = JsonMapper.builder().build();

    @Autowired
    OpenMeteo(MaritimeProperties props) {
        this(RestClient.builder().requestFactory(withTimeouts()).build(), props.weather());
    }

    OpenMeteo(RestClient http, MaritimeProperties.Weather settings) {
        this.http = http;
        this.settings = settings;
    }

    private static JdkClientHttpRequestFactory withTimeouts() {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        factory.setReadTimeout(Duration.ofSeconds(15));
        return factory;
    }

    @Override
    public Forecast hourly(List<Place> points, Instant start, int hours) {
        if (!settings.enabled()) {
            throw new Unavailable("Looking up wind and current is turned off on this server");
        }
        if (points.isEmpty()) {
            throw new IllegalArgumentException("No points to look up");
        }
        Instant first = start.truncatedTo(ChronoUnit.HOURS);
        List<Series> wind = series(air(points, first, hours, "wind_speed_10m,wind_direction_10m"),
                "wind_speed_10m", "wind_direction_10m", true, first, hours);
        List<Series> current = series(fetch(settings.marineUrl(), points, first, hours, "ocean_current_velocity,ocean_current_direction"),
                "ocean_current_velocity", "ocean_current_direction", false, first, hours);
        for (var part : Map.of("wind", wind, "current", current).entrySet()) {
            if (part.getValue().isEmpty()) {
                throw new Unavailable("No %s data from %s UTC for %d h here".formatted(part.getKey(), HOUR.format(first), hours));
            }
        }
        return new Forecast(wind, current, SOURCE);
    }

    @Override
    public SeaState seaState(Place place, Instant at) {
        if (!settings.enabled()) {
            throw new Unavailable("Looking up sea conditions is turned off on this server");
        }
        Instant hour = at.truncatedTo(ChronoUnit.HOURS);
        Reading air = new Reading(air(List.of(place), hour, 1,
                "wind_speed_10m,wind_direction_10m,wind_gusts_10m,temperature_2m,visibility"), hour);
        Reading sea = new Reading(fetch(settings.marineUrl(), List.of(place), hour, 1,
                "wave_height,wave_direction,wave_period,ocean_current_velocity,ocean_current_direction,sea_surface_temperature"), hour);
        SeaState state = new SeaState(hour,
                air.speed("wind_speed_10m"), air.speed("wind_gusts_10m"), air.value("wind_direction_10m", "°"),
                air.value("temperature_2m", "°C"), air.value("visibility", "m"),
                sea.value("wave_height", "m"), sea.value("wave_period", "s"), sea.value("wave_direction", "°"),
                sea.speed("ocean_current_velocity"), sea.value("ocean_current_direction", "°"),
                sea.value("sea_surface_temperature", "°C"), SEA_SOURCE);
        if (state.windSpeedMps() == null && state.waveHeightM() == null && state.currentSpeedMps() == null) {
            throw new Unavailable("No sea data for %s UTC here".formatted(HOUR.format(hour)));
        }
        return state;
    }

    /** One hour of one place's answer. A value that is missing, or in a unit this code does not know, reads as null. */
    private static final class Reading {
        private final JsonNode place;
        private final Integer row;

        Reading(JsonNode body, Instant hour) {
            place = body != null && body.isArray() ? body.path(0) : body;
            JsonNode times = place == null ? null : place.path("hourly").path("time");
            Integer found = null;
            for (int i = 0; times != null && i < times.size() && found == null; i++) {
                found = times.get(i).asLong() == hour.getEpochSecond() ? i : null;
            }
            row = found;
        }

        Double value(String name, String unit) {
            if (row == null || !unit.equals(place.path("hourly_units").path(name).asString(""))) {
                return null;
            }
            JsonNode v = place.path("hourly").path(name).get(row);
            return v != null && v.isNumber() ? v.asDouble() : null;
        }

        Double speed(String name) {
            Double toMps = TO_METRES_PER_SECOND.get(place == null ? "" : place.path("hourly_units").path(name).asString(""));
            if (toMps == null || row == null) {
                return null;
            }
            JsonNode v = place.path("hourly").path(name).get(row);
            return v != null && v.isNumber() ? Math.round(v.asDouble() * toMps * 100) / 100.0 : null;
        }
    }

    /** Wind and air, from the archive of past forecasts when the hours are older than the forecast service keeps. */
    private JsonNode air(List<Place> points, Instant first, int hours, String variables) {
        try {
            return fetch(settings.forecastUrl(), points, first, hours, variables);
        } catch (Unavailable e) {
            String archive = settings.historicalUrl();
            if (archive == null || archive.isBlank() || !String.valueOf(e.getMessage()).contains("out of allowed range")) {
                throw e;
            }
            return fetch(archive, points, first, hours, variables);
        }
    }

    private JsonNode fetch(String url, List<Place> points, Instant first, int hours, String variables) {
        UriComponentsBuilder uri = UriComponentsBuilder.fromUriString(url)
                .queryParam("latitude", join(points, Place::lat))
                .queryParam("longitude", join(points, Place::lon))
                .queryParam("hourly", variables)
                .queryParam("wind_speed_unit", "ms")
                .queryParam("cell_selection", "sea")
                .queryParam("timeformat", "unixtime")
                .queryParam("start_hour", HOUR.format(first))
                .queryParam("end_hour", HOUR.format(first.plus(Duration.ofHours(hours - 1L))));
        if (settings.apiKey() != null && !settings.apiKey().isBlank()) {
            uri.queryParam("apikey", settings.apiKey());
        }
        URI address = uri.build().encode().toUri();
        try {
            return http.get().uri(address).retrieve().body(JsonNode.class);
        } catch (RestClientResponseException e) {
            String reason = json.readTree(e.getResponseBodyAsString()).path("reason").asString(e.getStatusText());
            throw new Unavailable("The weather service refused: " + reason);
        } catch (RestClientException | tools.jackson.core.JacksonException e) {
            throw new Unavailable("The weather service did not answer");
        }
    }

    private static String join(List<Place> points, java.util.function.ToDoubleFunction<Place> part) {
        return points.stream().map(p -> String.format(Locale.ROOT, "%.4f", part.applyAsDouble(p))).collect(Collectors.joining(","));
    }

    /** One series per place answered; a place with any hour missing is left out rather than guessed. */
    private static List<Series> series(JsonNode body, String speedName, String directionName, boolean directionIsFrom,
                                       Instant first, int hours) {
        List<JsonNode> places = new ArrayList<>();
        if (body != null && body.isArray()) {
            for (int i = 0; i < body.size(); i++) {
                places.add(body.get(i));
            }
        } else if (body != null) {
            places.add(body);
        }
        List<Series> out = new ArrayList<>();
        for (JsonNode place : places) {
            String unit = place.path("hourly_units").path(speedName).asString("");
            Double toMps = TO_METRES_PER_SECOND.get(unit);
            if (toMps == null) {
                throw new Unavailable("Unexpected unit for " + speedName + ": " + unit);
            }
            JsonNode times = place.path("hourly").path("time");
            Map<Long, Integer> row = new HashMap<>();
            for (int i = 0; i < times.size(); i++) {
                row.put(times.get(i).asLong(), i);
            }
            double[] east = new double[hours];
            double[] north = new double[hours];
            boolean complete = true;
            for (int h = 0; h < hours && complete; h++) {
                Integer i = row.get(first.getEpochSecond() + 3600L * h);
                JsonNode speed = i == null ? null : place.path("hourly").path(speedName).get(i);
                JsonNode direction = i == null ? null : place.path("hourly").path(directionName).get(i);
                complete = speed != null && speed.isNumber() && direction != null && direction.isNumber();
                if (complete) {
                    double mps = speed.asDouble() * toMps * (directionIsFrom ? -1 : 1);
                    double angle = Math.toRadians(direction.asDouble());
                    east[h] = mps * Math.sin(angle);
                    north[h] = mps * Math.cos(angle);
                }
            }
            if (complete) {
                out.add(new Series(new Place(place.path("latitude").asDouble(), place.path("longitude").asDouble()), east, north));
            }
        }
        return out;
    }
}
