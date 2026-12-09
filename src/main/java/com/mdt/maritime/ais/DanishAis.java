package com.mdt.maritime.ais;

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
