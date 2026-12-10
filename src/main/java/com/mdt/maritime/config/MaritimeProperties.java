package com.mdt.maritime.config;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("maritime")
public record MaritimeProperties(
        Path uploadDir,
        Path firstLoginFile,
        double alertMinConfidence,
        List<String> allowedOrigins,
        Duration mockDelay,
        Weather weather,
        Sentinel sentinel,
        DanishAis danishAis,
        Clip clip) {

    /**
     * The RemoteCLIP helper in ai-service/, which turns text and pictures into vectors for the search. When it is
     * off or not running, the search falls back to matching words to the labels the rules know.
     */
    public record Clip(boolean enabled, String url) {
    }

    /**
     * Where drift predictions look up wind and current. The forecast service keeps about 3 months; older hours come
     * from {@code historicalUrl}, its archive of past forecasts.
     */
    public record Weather(boolean enabled, String forecastUrl, String historicalUrl, String marineUrl, String apiKey) {
    }

    /** Where real Sentinel-1 radar pictures are searched for and cut out: Microsoft Planetary Computer. */
    public record Sentinel(boolean enabled, String stacUrl, String dataUrl, String collection) {
    }

    /** Where the Danish Maritime Authority publishes one AIS file per day, e.g. aisdk-2026-12-06.zip. */
    public record DanishAis(boolean enabled, String url) {
    }
}
