package com.mdt.maritime.image;

import com.mdt.maritime.common.BoundingBox;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.plugins.tiff.TIFFDirectory;
import javax.imageio.plugins.tiff.TIFFField;
import javax.imageio.stream.ImageInputStream;
import lombok.extern.slf4j.Slf4j;
import org.locationtech.proj4j.CRSFactory;
import org.locationtech.proj4j.CoordinateTransform;
import org.locationtech.proj4j.CoordinateTransformFactory;
import org.locationtech.proj4j.ProjCoordinate;

/** Reads where on Earth a GeoTIFF was taken. Only the header is read, so large files are fine. */
@Slf4j
public final class GeoTiff {

    private static final int PIXEL_SCALE = 33550;
    private static final int TIE_POINT = 33922;
    private static final int TRANSFORMATION = 34264;
    private static final int GEO_KEYS = 34735;

    private static final int KEY_MODEL_TYPE = 1024;
    private static final int KEY_RASTER_TYPE = 1025;
    private static final int KEY_PROJECTED_CRS = 3072;

    private static final int MODEL_PROJECTED = 1;
    private static final int MODEL_GEOGRAPHIC = 2;
    private static final int RASTER_PIXEL_IS_POINT = 2;
    private static final int USER_DEFINED = 32767;

    private static final int EDGE_SAMPLES = 16;

    private GeoTiff() {
    }

    /** Empty when the file is not a GeoTIFF, or uses a location format this does not understand. */
    public static Optional<BoundingBox> locate(Path file) {
        ImageReader reader = ImageIO.getImageReadersByFormatName("tiff").next();
        try (ImageInputStream in = ImageIO.createImageInputStream(file.toFile())) {
            reader.setInput(in, true, false);
            TIFFDirectory dir = TIFFDirectory.createFromMetadata(reader.getImageMetadata(0));
            return locate(dir, reader.getWidth(0), reader.getHeight(0));
        } catch (IOException | RuntimeException e) {
            log.info("No location read from {}: {}", file.getFileName(), e.getMessage());
            return Optional.empty();
        } finally {
            reader.dispose();
        }
    }

    private static Optional<BoundingBox> locate(TIFFDirectory dir, int width, int height) {
        double[] m = pixelToMap(dir);
        Map<Integer, Integer> keys = geoKeys(dir);
        int model = keys.getOrDefault(KEY_MODEL_TYPE, 0);
        int epsg = keys.getOrDefault(KEY_PROJECTED_CRS, USER_DEFINED);
        if (m == null || (model != MODEL_GEOGRAPHIC && (model != MODEL_PROJECTED || epsg == USER_DEFINED))) {
            return Optional.empty();
        }
        CoordinateTransform toLonLat = null;
        if (model == MODEL_PROJECTED) {
            CRSFactory crs = new CRSFactory();
            toLonLat = new CoordinateTransformFactory().createTransform(crs.createFromName("EPSG:" + epsg),
                    crs.createFromParameters("WGS84", "+proj=longlat +datum=WGS84 +no_defs"));
        }

        double offset = keys.getOrDefault(KEY_RASTER_TYPE, 0) == RASTER_PIXEL_IS_POINT ? -0.5 : 0;
        double minLon = Double.POSITIVE_INFINITY;
        double minLat = Double.POSITIVE_INFINITY;
        double maxLon = Double.NEGATIVE_INFINITY;
        double maxLat = Double.NEGATIVE_INFINITY;
        // Projected edges are curved in lon/lat, so corners alone could cut off part of the picture.
        for (int a = 0; a <= EDGE_SAMPLES; a++) {
            for (int b = 0; b <= EDGE_SAMPLES; b++) {
                boolean onEdge = a == 0 || b == 0 || a == EDGE_SAMPLES || b == EDGE_SAMPLES;
                if (!onEdge) {
                    continue;
                }
                double px = (double) width * a / EDGE_SAMPLES + offset;
                double py = (double) height * b / EDGE_SAMPLES + offset;
                ProjCoordinate p = new ProjCoordinate(m[0] * px + m[1] * py + m[2], m[3] * px + m[4] * py + m[5]);
                if (toLonLat != null) {
                    p = toLonLat.transform(p, new ProjCoordinate());
                }
                minLon = Math.min(minLon, p.x);
                maxLon = Math.max(maxLon, p.x);
                minLat = Math.min(minLat, p.y);
                maxLat = Math.max(maxLat, p.y);
            }
        }
        return Optional.of(new BoundingBox(minLon, minLat, maxLon, maxLat));
    }

    /** x = m0*px + m1*py + m2 and y = m3*px + m4*py + m5 */
    private static double[] pixelToMap(TIFFDirectory dir) {
        TIFFField t = dir.getTIFFField(TRANSFORMATION);
        if (t != null && t.getCount() >= 8) {
            return new double[] {t.getAsDouble(0), t.getAsDouble(1), t.getAsDouble(3),
                    t.getAsDouble(4), t.getAsDouble(5), t.getAsDouble(7)};
        }
        TIFFField scale = dir.getTIFFField(PIXEL_SCALE);
        TIFFField tie = dir.getTIFFField(TIE_POINT);
        if (scale == null || tie == null || tie.getCount() < 6) {
            return null;
        }
        double sx = scale.getAsDouble(0);
        double sy = scale.getAsDouble(1);
        return new double[] {sx, 0, tie.getAsDouble(3) - tie.getAsDouble(0) * sx,
                0, -sy, tie.getAsDouble(4) + tie.getAsDouble(1) * sy};
    }

    private static Map<Integer, Integer> geoKeys(TIFFDirectory dir) {
        Map<Integer, Integer> keys = new HashMap<>();
        TIFFField f = dir.getTIFFField(GEO_KEYS);
        if (f != null) {
            for (int i = 4; i + 3 < f.getCount(); i += 4) {
                boolean storedInline = f.getAsInt(i + 1) == 0;
                if (storedInline) {
                    keys.put(f.getAsInt(i), f.getAsInt(i + 3));
                }
            }
        }
        return keys;
    }
}
