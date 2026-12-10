package com.mdt.maritime.sentinel;

import com.mdt.maritime.common.BoundingBox;
import com.mdt.maritime.common.Errors;
import com.mdt.maritime.common.FileStorage;
import com.mdt.maritime.image.GeoTiff;
import com.mdt.maritime.image.ImageResponse;
import com.mdt.maritime.image.SatelliteImage;
import com.mdt.maritime.image.SatelliteImageRepository;
import com.mdt.maritime.image.Sensor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Finds real satellite pictures of an area (Sentinel-1 radar, Sentinel-2 optical, Landsat thermal) and brings the
 * area in as a picture to analyse.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SentinelService {

    /** Planetary Computer cuts out at most 2048 pixels a side: 20 km keeps the full 10 m detail. */
    static final double MAX_SIDE_KM = 20;
    static final double MIN_SIDE_KM = 1;
    /** Pictures covering less of the area than this are not offered. */
    static final double MIN_COVER = 0.05;
    static final int MAX_DAYS = 180;

    private final PlanetaryComputer pc;
    private final SatelliteImageRepository images;
    private final FileStorage storage;

    /**
     * @param coverPct how much of the area the picture covers
     * @param cloudPct how much of the whole scene is cloud, for optical and thermal pictures; null for radar
     * @param importedImageId the picture already brought in for this exact area, if any
     */
    public record SceneResponse(String id, Instant capturedAt, String satellite, String orbit, Integer relativeOrbit,
                                List<String> polarisations, int coverPct, java.util.UUID importedImageId, String credit,
                                String mission, Integer cloudPct) {
    }

    public List<SceneResponse> search(BoundingBox area, int days) {
        return search(Mission.SENTINEL_1, area, days);
    }

    public List<SceneResponse> search(Mission mission, BoundingBox area, int days) {
        enabled();
        check(area);
        if (days < 1 || days > MAX_DAYS) {
            throw Errors.badRequest("days must be 1 to " + MAX_DAYS);
        }
        Instant to = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        Instant from = to.minus(Duration.ofDays(days));
        return pc.search(mission, area, from, to).stream()
                .map(s -> new SceneResponse(s.id(), s.capturedAt(), s.platform(), s.orbit(), s.relativeOrbit(), s.polarisations(),
                        (int) Math.round(100 * s.covers(area)),
                        images.findFirstByFilename(filename(mission, s.id(), area)).map(SatelliteImage::getId).orElse(null),
                        credit(mission, s.capturedAt()), mission.key(),
                        s.cloudPct() == null ? null : (int) Math.round(s.cloudPct())))
                .filter(s -> s.coverPct() >= MIN_COVER * 100)
                .toList();
    }

    /** Cuts the area out of a Sentinel-1 picture at 10 m per pixel and stores it like an upload. */
    public ImageResponse importArea(String sceneId, BoundingBox area) {
        return importArea(Mission.SENTINEL_1, sceneId, area);
    }

    /** Cuts the area out of the picture at the satellite's pixel size and stores it like an upload. */
    public ImageResponse importArea(Mission mission, String sceneId, BoundingBox area) {
        enabled();
        check(area);
        String filename = filename(mission, sceneId, area);
        var existing = images.findFirstByFilename(filename);
        if (existing.isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This area of the picture is already in the dashboard (image " + existing.get().getId() + ")");
        }
        PlanetaryComputer.Scene scene = pc.scene(mission, sceneId);
        double cover = scene.covers(area);
        if (cover < MIN_COVER) {
            throw Errors.badRequest("The picture covers only %.0f%% of this area".formatted(cover * 100));
        }
        int width = (int) Math.round(widthKm(area) * 1000 / mission.pixelM);
        int height = (int) Math.round(heightKm(area) * 1000 / mission.pixelM);
        String stored = storage.newName("tif");
        Path file = storage.path(stored);
        long started = System.nanoTime();
        try {
            pc.download(mission, sceneId, area, width, height, file);
            BoundingBox box = GeoTiff.locate(file).orElse(area);
            SatelliteImage image = images.save(SatelliteImage.builder()
                    .filename(filename)
                    .storedPath(stored)
                    .sizeBytes(Files.size(file))
                    .sensor(mission.sensor)
                    .provider(provider(mission, scene))
                    .cloudCoverPct(scene.cloudPct())
                    .capturedAt(scene.capturedAt())
                    .minLon(box.minLon()).minLat(box.minLat()).maxLon(box.maxLon()).maxLat(box.maxLat())
                    .createdAt(Instant.now())
                    .build());
            log.info("Imported {} as {}x{} pixels ({} MB) in {} s", sceneId, width, height, Files.size(file) >> 20,
                    (System.nanoTime() - started) / 1_000_000_000);
            return ImageResponse.from(image);
        } catch (IOException | RuntimeException e) {
            storage.delete(stored);
            if (e instanceof RuntimeException r) {
                throw r;
            }
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Could not store the picture", e);
        }
    }

    static String credit(Instant capturedAt) {
        return credit(Mission.SENTINEL_1, capturedAt);
    }

    static String credit(Mission mission, Instant capturedAt) {
        return mission.credit(capturedAt.atZone(java.time.ZoneOffset.UTC).getYear());
    }

    private static String provider(Mission mission, PlanetaryComputer.Scene scene) {
        String cloud = scene.cloudPct() == null ? "" : ", %.0f%% cloud over the whole scene".formatted(scene.cloudPct());
        return switch (mission) {
            case SENTINEL_1 -> "%s (Copernicus, ESA) via Microsoft Planetary Computer: %s orbit%s, VV polarisation, %.0f m pixels".formatted(
                    scene.platform(), scene.orbit() == null ? "unknown" : scene.orbit(),
                    scene.relativeOrbit() == null ? "" : " " + scene.relativeOrbit(), mission.pixelM);
            case SENTINEL_2 -> "%s (Copernicus, ESA) via Microsoft Planetary Computer: true colour, %.0f m pixels%s".formatted(
                    scene.platform(), mission.pixelM, cloud);
            case LANDSAT -> ("%s (USGS, NASA) via Microsoft Planetary Computer: surface temperature, band 10, %.0f m pixels "
                    + "(measured at 100 m)%s").formatted(scene.platform(), mission.pixelM, cloud);
        };
    }

    /** The same picture and area always get the same name, so an area is not brought in twice. */
    static String filename(String sceneId, BoundingBox a) {
        return filename(Mission.SENTINEL_1, sceneId, a);
    }

    static String filename(Mission mission, String sceneId, BoundingBox a) {
        return String.format(Locale.ROOT, "%s_%s_%.4f_%.4f_%.4f_%.4f.tif", sceneId, mission.asset,
                a.minLon(), a.minLat(), a.maxLon(), a.maxLat());
    }

    static double widthKm(BoundingBox a) {
        return (a.maxLon() - a.minLon()) * 111.195 * Math.cos(Math.toRadians((a.minLat() + a.maxLat()) / 2));
    }

    static double heightKm(BoundingBox a) {
        return (a.maxLat() - a.minLat()) * 111.195;
    }

    private static void check(BoundingBox area) {
        double w = widthKm(area);
        double h = heightKm(area);
        if (w > MAX_SIDE_KM || h > MAX_SIDE_KM) {
            throw Errors.badRequest("Choose an area at most %.0f km across; this one is %.0f km × %.0f km".formatted(MAX_SIDE_KM, w, h));
        }
        if (w < MIN_SIDE_KM || h < MIN_SIDE_KM) {
            throw Errors.badRequest("Choose an area at least 1 km across");
        }
    }

    private void enabled() {
        if (!pc.enabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Fetching satellite pictures is turned off on this server (maritime.sentinel.enabled)");
        }
    }
}
