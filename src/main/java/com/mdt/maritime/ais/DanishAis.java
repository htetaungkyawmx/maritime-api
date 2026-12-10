package com.mdt.maritime.ais;

import com.mdt.maritime.common.BoundingBox;
import com.mdt.maritime.common.Errors;
import com.mdt.maritime.config.MaritimeProperties;
import com.mdt.maritime.image.SatelliteImage;
import com.mdt.maritime.image.SatelliteImageRepository;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Real AIS for Danish waters from the Danish Maritime Authority, which publishes every position its receivers
 * heard as one ZIP per day (about 600 MB, 15 to 20 million rows). The file is read as it downloads and only the
 * positions near one picture, within an hour of it, are kept: nothing else is stored.
 */
@Slf4j
@Component
class DanishAis {

    /** The area the authority's receivers hear, roughly: the North Sea coast to the western Baltic. */
    static final double MIN_LON = 2.5;
    static final double MAX_LON = 17.5;
    static final double MIN_LAT = 53.0;
    static final double MAX_LAT = 59.5;

    private final MaritimeProperties.DanishAis settings;
    private final SatelliteImageRepository images;
    private final AisService ais;
    private final Opener opener;

    /** Opens one published file by name, e.g. aisdk-2026-12-06.zip. */
    interface Opener {
        InputStream open(String file) throws IOException;
    }

    @Autowired
    DanishAis(MaritimeProperties props, SatelliteImageRepository images, AisService ais) {
        this(props.danishAis(), images, ais, overHttp(props.danishAis().url()));
    }

    DanishAis(MaritimeProperties.DanishAis settings, SatelliteImageRepository images, AisService ais, Opener opener) {
        this.settings = settings;
        this.images = images;
        this.ais = ais;
        this.opener = opener;
    }

    static boolean covers(double lat, double lon) {
        return lat >= MIN_LAT && lat <= MAX_LAT && lon >= MIN_LON && lon <= MAX_LON;
    }

    /** The day files that hold the hour either side of {@code at}, e.g. aisdk-2026-12-06.zip. */
    static List<String> files(Instant at) {
        return Stream.of(at.minus(AisMatcher.WINDOW), at.plus(AisMatcher.WINDOW))
                .map(t -> LocalDate.ofInstant(t, ZoneOffset.UTC))
                .distinct()
                .map(day -> "aisdk-" + day + ".zip")
                .toList();
    }

    static AisCsv.Window window(SatelliteImage image) {
        double margin = AisService.SEARCH_MARGIN_DEG;
        return new AisCsv.Window(image.getCapturedAt().minus(AisMatcher.WINDOW), image.getCapturedAt().plus(AisMatcher.WINDOW),
                image.getMinLon() - margin, image.getMinLat() - margin, image.getMaxLon() + margin, image.getMaxLat() + margin);
    }

    /** Largest area one day may be loaded for: about 100 km a side keeps a day of a busy strait in hand. */
    static final double MAX_SIDE_KM = 100;
    /** One report per ship a minute is plenty for its track and behaviour. */
    static final Duration EVERY = Duration.ofMinutes(1);

    /**
     * Loads a whole UTC day of positions in one area, for ships' behaviour: stops, meetings and gaps take hours to
     * show. May take a few minutes, most of it downloading.
     */
    AisImportResponse loadDay(LocalDate day, BoundingBox area, String user) throws IOException {
        if (!settings.enabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Fetching Danish AIS is turned off on this server (maritime.danish-ais.enabled)");
        }
        if (!covers(area.minLat(), area.minLon()) || !covers(area.maxLat(), area.maxLon())) {
            throw Errors.badRequest("The Danish Maritime Authority's AIS covers Danish waters only (%.1f–%.1f°N, %.1f–%.1f°E)"
                    .formatted(MIN_LAT, MAX_LAT, MIN_LON, MAX_LON));
        }
        double midLat = Math.toRadians((area.minLat() + area.maxLat()) / 2);
        double wide = (area.maxLon() - area.minLon()) * 111.195 * Math.cos(midLat);
        double high = (area.maxLat() - area.minLat()) * 111.195;
        if (wide > MAX_SIDE_KM || high > MAX_SIDE_KM) {
            throw Errors.badRequest("Choose an area at most %.0f km across; this one is %.0f km × %.0f km"
                    .formatted(MAX_SIDE_KM, wide, high));
        }
        if (!day.isBefore(LocalDate.now(ZoneOffset.UTC))) {
            throw Errors.badRequest("Choose a day before today: each day's AIS is published a day or two later");
        }
        String file = "aisdk-" + day + ".zip";
        Instant from = day.atStartOfDay(ZoneOffset.UTC).toInstant();
        AisCsv.Window window = new AisCsv.Window(from, from.plus(Duration.ofDays(1)).minusMillis(1), area.minLon(), area.minLat(),
                area.maxLon(), area.maxLat());
        long started = System.nanoTime();
        try (InputStream in = AisFiles.firstCsv(opener.open(file))) {
            AisImportResponse loaded = ais.load("Danish Maritime Authority %s, %.2f–%.2f°N %.2f–%.2f°E".formatted(file,
                    area.minLat(), area.maxLat(), area.minLon(), area.maxLon()), in, window, EVERY, user);
            log.info("Read {} for {} in {} s", file, area, (System.nanoTime() - started) / 1_000_000_000);
            return loaded;
        } catch (AisCsv.Unreadable e) {
            throw Errors.badRequest(file + ": " + e.getMessage());
        }
    }

    /** Loads the positions around one picture; may take a few minutes, most of it downloading. */
    List<AisImportResponse> loadFor(UUID imageId, String user) throws IOException {
        if (!settings.enabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Fetching Danish AIS is turned off on this server (maritime.danish-ais.enabled)");
        }
        SatelliteImage image = images.findById(imageId).orElseThrow(() -> Errors.notFound("Image", imageId));
        double lat = (image.getMinLat() + image.getMaxLat()) / 2;
        double lon = (image.getMinLon() + image.getMaxLon()) / 2;
        if (!covers(lat, lon)) {
            throw Errors.badRequest("The Danish Maritime Authority's AIS covers Danish waters only. "
                    + "For this area, upload a CSV file from your AIS provider");
        }
        AisCsv.Window window = window(image);
        List<AisImportResponse> loaded = new ArrayList<>();
        for (String file : files(image.getCapturedAt())) {
            long started = System.nanoTime();
            try (InputStream in = AisFiles.firstCsv(opener.open(file))) {
                loaded.add(ais.load("Danish Maritime Authority " + file, in, window, user));
            } catch (AisCsv.Unreadable e) {
                throw Errors.badRequest(file + ": " + e.getMessage());
            }
            log.info("Read {} for image {} in {} s", file, imageId, (System.nanoTime() - started) / 1_000_000_000);
        }
        return loaded;
    }

    private static Opener overHttp(String base) {
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        return file -> {
            HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/" + file)).GET().build();
            HttpResponse<InputStream> response;
            try {
                response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted", e);
            } catch (IOException e) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "The Danish Maritime Authority's AIS server did not answer: " + e.getMessage());
            }
            if (response.statusCode() != 200) {
                response.body().close();
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, ("The Danish Maritime Authority has not published %s. "
                        + "Day files appear a day or two later; older days are kept as one file per month").formatted(file));
            }
            return response.body();
        };
    }
}
