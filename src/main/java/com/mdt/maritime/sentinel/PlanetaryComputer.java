package com.mdt.maritime.sentinel;

import com.mdt.maritime.common.BoundingBox;
import com.mdt.maritime.config.MaritimeProperties;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sentinel-1 radar pictures from Microsoft Planetary Computer: its STAC catalogue to find them, and its data API to
 * cut out one area at 10 m per pixel, so only that area is downloaded. The pictures are "radiometrically terrain
 * corrected" (RTC): brightness is comparable across a picture and between pictures, and north is up.
 */
@Component
class PlanetaryComputer {

    private static final Pattern SCENE_ID = Pattern.compile("[A-Za-z0-9_]{10,120}");

    private final RestClient http;
    private final MaritimeProperties.Sentinel settings;
    private final JsonMapper json = JsonMapper.builder().build();

    /**
     * One radar picture as catalogued.
     *
     * @param footprint the outline of the area it covers, as rings of lon, lat points
     */
    record Scene(String id, Instant capturedAt, String platform, String orbit, Integer relativeOrbit,
                 List<String> polarisations, List<List<double[]>> footprint, BoundingBox bounds) {

        /** The share of {@code area} inside the footprint, from a grid of sample points. */
        double covers(BoundingBox area) {
            int n = 24;
            int inside = 0;
            for (int i = 0; i < n; i++) {
                for (int j = 0; j < n; j++) {
                    double lon = area.minLon() + (i + 0.5) / n * (area.maxLon() - area.minLon());
                    double lat = area.minLat() + (j + 0.5) / n * (area.maxLat() - area.minLat());
                    if (footprint.stream().anyMatch(ring -> contains(ring, lon, lat))) {
                        inside++;
                    }
                }
            }
            return inside / (double) (n * n);
        }

        private static boolean contains(List<double[]> ring, double lon, double lat) {
            boolean in = false;
            for (int i = 0, j = ring.size() - 1; i < ring.size(); j = i++) {
                double[] a = ring.get(i);
                double[] b = ring.get(j);
                if ((a[1] > lat) != (b[1] > lat) && lon < (b[0] - a[0]) * (lat - a[1]) / (b[1] - a[1]) + a[0]) {
                    in = !in;
                }
            }
            return in;
        }
    }

    @Autowired
    PlanetaryComputer(MaritimeProperties props) {
        this(RestClient.builder().requestFactory(withTimeouts()).build(), props.sentinel());
    }

    PlanetaryComputer(RestClient http, MaritimeProperties.Sentinel settings) {
        this.http = http;
        this.settings = settings;
    }

    private static JdkClientHttpRequestFactory withTimeouts() {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL).build());
        factory.setReadTimeout(Duration.ofSeconds(180));
        return factory;
    }

    boolean enabled() {
        return settings.enabled();
    }

    /** Pictures that touch {@code area} taken between {@code from} and {@code to}, newest first. */
    List<Scene> search(BoundingBox area, Instant from, Instant to) {
        Map<String, Object> query = Map.of(
                "collections", List.of(settings.collection()),
                "bbox", List.of(area.minLon(), area.minLat(), area.maxLon(), area.maxLat()),
                "datetime", from + "/" + to,
                "limit", 100,
                "sortby", List.of(Map.of("field", "properties.datetime", "direction", "desc")));
        JsonNode body = json(() -> http.post().uri(settings.stacUrl() + "/search")
                .contentType(MediaType.APPLICATION_JSON)
                .body(json.writeValueAsString(query))
                .retrieve().body(String.class));
        List<Scene> scenes = new ArrayList<>();
        for (JsonNode feature : body.path("features")) {
            Scene s = scene(feature);
            if (s != null) {
                scenes.add(s);
            }
        }
        return scenes;
    }

    /** One picture by its catalogue name, e.g. S1D_IW_GRDH_1SDV_20261208T112443_…_rtc. */
    Scene scene(String id) {
        checkId(id);
        JsonNode body = json(() -> http.get()
                .uri(settings.stacUrl() + "/collections/{c}/items/{id}", settings.collection(), id)
                .retrieve().body(String.class));
        Scene s = scene(body);
        if (s == null) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Planetary Computer sent an unreadable entry for " + id);
        }
        return s;
    }

    /** Cuts {@code area} out of the picture's VV band as a GeoTIFF of 32-bit backscatter values; -32768 means no data. */
    void download(String id, BoundingBox area, int width, int height, Path to) {
        checkId(id);
        String url = String.format(Locale.ROOT, "%s/item/bbox/%.6f,%.6f,%.6f,%.6f/%dx%d.tif?collection=%s&item=%s&assets=vv&return_mask=false",
                settings.dataUrl(), area.minLon(), area.minLat(), area.maxLon(), area.maxLat(), width, height, settings.collection(), id);
        call(() -> http.get().uri(URI.create(url)).exchange((request, response) -> {
            if (!response.getStatusCode().is2xxSuccessful()) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                        "Planetary Computer could not cut out the picture (HTTP %d)".formatted(response.getStatusCode().value()));
            }
            try (InputStream in = response.getBody()) {
                Files.copy(in, to, StandardCopyOption.REPLACE_EXISTING);
            }
            return null;
        }));
    }

    private static void checkId(String id) {
        if (id == null || !SCENE_ID.matcher(id).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Not a Sentinel-1 picture name: " + id);
        }
    }

    private interface Call<T> {
        T run() throws IOException;
    }

    private JsonNode json(Call<String> call) {
        String text = call(call);
        try {
            return json.readTree(text == null ? "{}" : text);
        } catch (JacksonException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Planetary Computer sent an unreadable answer");
        }
    }

    private <T> T call(Call<T> call) {
        try {
            return call.run();
        } catch (RestClientResponseException e) {
            throw new ResponseStatusException(e.getStatusCode().value() == 404 ? HttpStatus.NOT_FOUND : HttpStatus.BAD_GATEWAY,
                    "Planetary Computer answered HTTP %d".formatted(e.getStatusCode().value()));
        } catch (RestClientException | IOException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Planetary Computer did not answer: " + e.getMessage());
        }
    }

    private static Scene scene(JsonNode f) {
        String id = f.path("id").asString(null);
        JsonNode p = f.path("properties");
        String datetime = p.path("datetime").asString(null);
        JsonNode box = f.path("bbox");
        if (id == null || datetime == null || box.size() < 4) {
            return null;
        }
        List<String> pols = new ArrayList<>();
        p.path("sar:polarizations").forEach(x -> pols.add(x.asString()));
        Integer relative = p.path("sat:relative_orbit").isNumber() ? p.path("sat:relative_orbit").asInt() : null;
        String platform = p.path("platform").asString("sentinel-1");
        return new Scene(id, Instant.parse(datetime), platform.isEmpty() ? "Sentinel-1"
                : "Sentinel-" + platform.substring(platform.indexOf('-') + 1).toUpperCase(Locale.ROOT),
                p.path("sat:orbit_state").asString(null), relative, pols, rings(f.path("geometry")),
                new BoundingBox(box.get(0).asDouble(), box.get(1).asDouble(), box.get(2).asDouble(), box.get(3).asDouble()));
    }

    /** The outer ring of each polygon. */
    private static List<List<double[]>> rings(JsonNode geometry) {
        List<List<double[]>> rings = new ArrayList<>();
        JsonNode c = geometry.path("coordinates");
        List<JsonNode> polygons = new ArrayList<>();
        if ("Polygon".equals(geometry.path("type").asString(""))) {
            polygons.add(c);
        } else if ("MultiPolygon".equals(geometry.path("type").asString(""))) {
            c.forEach(polygons::add);
        }
        for (JsonNode polygon : polygons) {
            List<double[]> ring = new ArrayList<>();
            polygon.path(0).forEach(pt -> ring.add(new double[] {pt.path(0).asDouble(), pt.path(1).asDouble()}));
            if (ring.size() >= 3) {
                rings.add(ring);
            }
        }
        return rings;
    }
}
