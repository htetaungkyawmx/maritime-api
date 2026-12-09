package com.mdt.maritime.ai;

import com.mdt.maritime.common.LandMask;
import com.mdt.maritime.config.MaritimeProperties;
import com.mdt.maritime.image.SatelliteImage;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Fake results at random places, for tests. Same image, same answer. Turned on with maritime.ai.engine=mock. */
@Component
@ConditionalOnProperty(name = "maritime.ai.engine", havingValue = "mock")
@RequiredArgsConstructor
class MockAiEngine implements AiEngine {

    private final MaritimeProperties props;
    private final LandMask land;

    @Override
    public String modelName() {
        return "mock-v0";
    }

    @Override
    public List<Finding> detect(SatelliteImage image) {
        pause();
        Random random = new Random(image.getId().hashCode());
        return List.of(
                finding(image, random, "life_raft", 0.85, "MOCK: bright compact shape against dark water"),
                finding(image, random, "container", 0.60, "MOCK: rectangular outline, no wake behind it"),
                finding(image, random, "unknown_object", 0.40, "MOCK: does not match waves, wakes or known vessels"));
    }

    @Override
    public List<Finding> search(SatelliteImage image, String text, List<Path> references) {
        pause();
        boolean hasText = text != null && !text.isBlank();
        String label = hasText ? text.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", "_") : "reference_match";
        Random random = new Random(image.getId().hashCode() * 31L + label.hashCode());
        return List.of(finding(image, random, label, 0.75,
                "MOCK: matched " + (hasText ? "text \"" + text.strip() + "\"" : "")
                        + (hasText && !references.isEmpty() ? " and " : "")
                        + (references.isEmpty() ? "" : references.size() + " reference image(s)")));
    }

    private Finding finding(SatelliteImage image, Random random, String label, double baseConfidence, String why) {
        double confidence = Math.round((baseConfidence + random.nextDouble() * 0.1) * 100) / 100.0;
        double lat;
        double lon;
        int tries = 0;
        do { // a life raft in the middle of an island would look silly in a demo
            lat = image.getMinLat() + random.nextDouble() * (image.getMaxLat() - image.getMinLat());
            lon = image.getMinLon() + random.nextDouble() * (image.getMaxLon() - image.getMinLon());
        } while (land.isLand(lat, lon) && ++tries < 200);
        return new Finding(label, confidence, lat, lon, new Explanation(why, List.of(
                new Explanation.Factor("sensor", image.getSensor().name()),
                new Explanation.Factor("note", "Mock result, not a real detection"))));
    }

    private void pause() {
        try {
            Thread.sleep(props.mockDelay());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted", e);
        }
    }
}
