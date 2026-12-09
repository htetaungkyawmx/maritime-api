package com.mdt.maritime.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.mdt.maritime.common.BoundingBox;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GeoTiffTest {

    @TempDir
    Path dir;

    private Path write(byte[] content) throws IOException {
        return Files.write(dir.resolve("a.tif"), content);
    }

    @Test
    void readsLonLatImage() throws IOException {
        BoundingBox box = GeoTiff.locate(write(GeoTiffFile.create(100, 50, 103.5, 1.5, 0.01, 0))).orElseThrow();
        assertThat(box.minLon()).isCloseTo(103.5, within(1e-9));
        assertThat(box.maxLon()).isCloseTo(104.5, within(1e-9));
        assertThat(box.maxLat()).isCloseTo(1.5, within(1e-9));
        assertThat(box.minLat()).isCloseTo(1.0, within(1e-9));
    }

    /** UTM zone 52N is centred on 129 degrees east, where x is exactly 500 km. */
    @Test
    void convertsUtmMetresToDegrees() throws IOException {
        BoundingBox box = GeoTiff.locate(write(GeoTiffFile.create(200, 100, 490_000, 5_000, 100, 32652))).orElseThrow();
        assertThat((box.minLon() + box.maxLon()) / 2).isCloseTo(129.0, within(1e-6));
        assertThat((box.minLat() + box.maxLat()) / 2).isCloseTo(0, within(1e-6));
        // 10 km at the equator on the central meridian: 10000 / 0.9996 / 111319.49 degrees
        assertThat(box.maxLon() - 129).isCloseTo(0.08987, within(1e-4));
    }

    @Test
    void understandsTheKoreanNationalGrid() throws IOException {
        // EPSG:5179 is centred on 127.5 E, 38 N at x = 1,000,000 and y = 2,000,000
        BoundingBox box = GeoTiff.locate(write(GeoTiffFile.create(20, 20, 999_000, 2_001_000, 100, 5179))).orElseThrow();
        assertThat((box.minLon() + box.maxLon()) / 2).isCloseTo(127.5, within(1e-4));
        assertThat((box.minLat() + box.maxLat()) / 2).isCloseTo(38.0, within(1e-4));
    }

    @Test
    void otherFilesHaveNoLocation() throws IOException {
        assertThat(GeoTiff.locate(write("not a picture".getBytes()))).isEmpty();
        assertThat(GeoTiff.locate(write(new byte[0]))).isEmpty();
    }
}
