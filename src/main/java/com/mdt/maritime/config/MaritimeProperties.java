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
        Weather weather) {

    /** Where drift predictions look up wind and current. */
    public record Weather(boolean enabled, String forecastUrl, String marineUrl, String apiKey) {
    }
}
