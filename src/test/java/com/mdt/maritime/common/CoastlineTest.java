package com.mdt.maritime.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CoastlineTest {

    private static Coastline coast;

    @BeforeAll
    static void load() throws IOException {
        coast = new Coastline();
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "Singapore, 1.35, 103.82, true",
            "Batam, 1.08, 104.03, true",
            "Bintan, 1.05, 104.5, true",
            "a cape of Bintan that a coarser map missed, 1.1831, 104.3525, true",
            "a small island off Singapore, 1.2205, 103.848, true",
            "Singapore Strait, 1.22, 104.0, false",
            "Yangon, 16.85, 96.18, true",
            "Andaman Sea, 13.0, 96.0, false",
            "Seoul, 37.57, 126.98, true",
            "Jeju, 33.37, 126.53, true",
            "Korea Strait, 34.6, 129.0, false",
            "North Pole, 89.5, 10, false",
            "Siberia just west of the date line, 67.5, 179.9, true",
            "Siberia just east of the date line, 67.5, -179.9, true",
            "Pacific on the date line, 0, 180, false",
            "longitude given past 180, 37.57, -233.02, true"})
    void knowsLandFromSea(String name, double lat, double lon, boolean land) {
        assertThat(coast.isLand(lat, lon)).isEqualTo(land);
    }
}
