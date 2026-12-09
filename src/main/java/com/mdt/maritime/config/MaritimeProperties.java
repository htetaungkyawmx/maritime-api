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
        DanishAis danishAis) {

    /** Where drift predictions look up wind and current. */
    public record Weather(boolean enabled, String forecastUrl, String marineUrl, String apiKey) {
    }

    /** Where real Sentinel-1 radar pictures are searched for and cut out: Microsoft Planetary Computer. */
    public record Sentinel(boolean enabled, String stacUrl, String dataUrl, String collection) {
    }

    /** Where the Danish Maritime Authority publishes one AIS file per day, e.g. aisdk-2026-12-06.zip. */
    public record DanishAis(boolean enabled, String url) {
    }
}
