package com.mdt.maritime.sentinel;

import com.mdt.maritime.image.Sensor;
import java.util.Arrays;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** The free satellites whose pictures can be fetched from Microsoft Planetary Computer, and what is taken from each. */
public enum Mission {

    /** Radar: sees through cloud and at night. VV backscatter, terrain corrected. */
    SENTINEL_1("sentinel-1", "sentinel-1-rtc", Sensor.SAR, 10, "vv",
            "Contains modified Copernicus Sentinel data %d, processed by ESA; terrain-corrected and served by Microsoft Planetary Computer"),

    /** Optical: a true-colour photo by day; clouds hide the sea. 8-bit red, green, blue. */
    SENTINEL_2("sentinel-2", "sentinel-2-l2a", Sensor.EO, 10, "visual",
            "Contains modified Copernicus Sentinel data %d, processed by ESA; served by Microsoft Planetary Computer"),

    /**
     * Thermal: surface temperature from Landsat 8 and 9, band 10. Measured in 100 m pixels and delivered in 30 m ones,
     * so only large or very warm objects show. Values are kelvin = number × 0.00341802 + 149.
     */
    LANDSAT("landsat", "landsat-c2-l2", Sensor.THERMAL, 30, "lwir11",
            "Landsat Collection 2 surface temperature %d, courtesy of the U.S. Geological Survey; served by Microsoft Planetary Computer");

    final String key;
    final String collection;
    final Sensor sensor;
    final double pixelM;
    final String asset;
    private final String credit;

    Mission(String key, String collection, Sensor sensor, double pixelM, String asset, String credit) {
        this.key = key;
        this.collection = collection;
        this.sensor = sensor;
        this.pixelM = pixelM;
        this.asset = asset;
        this.credit = credit;
    }

    public String key() {
        return key;
    }

    String credit(int year) {
        return credit.formatted(year);
    }

    /** @param key sentinel-1, sentinel-2 or landsat; null means sentinel-1 */
    public static Mission of(String key) {
        if (key == null || key.isBlank()) {
            return SENTINEL_1;
        }
        String k = key.strip().toLowerCase(Locale.ROOT);
        return Arrays.stream(values()).filter(m -> m.key.equals(k)).findFirst().orElseThrow(() ->
                new ResponseStatusException(HttpStatus.BAD_REQUEST, "satellite must be sentinel-1, sentinel-2 or landsat"));
    }
}
