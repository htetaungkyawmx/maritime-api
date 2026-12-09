package com.mdt.maritime.ai;

import com.mdt.maritime.image.SatelliteImage;
import java.nio.file.Path;
import java.util.List;

/**
 * The boundary with the AI team. Today {@link MockAiEngine} answers; later, one new class that
 * calls the Python service over HTTP replaces it and nothing else changes.
 */
public interface AiEngine {

    /** Stored with every detection, so mock results can never be mistaken for real ones. */
    String modelName();

    /** Finds anything unusual in the image. */
    List<Finding> detect(SatelliteImage image);

    /** Finds a specific object from a text description, reference images, or both. */
    List<Finding> search(SatelliteImage image, String text, List<Path> references);

    /** @param outline the shape found, as [lon, lat] corners of a closed ring; null when there is none */
    record Finding(String label, double confidence, double lat, double lon, Explanation explanation,
                   List<List<Double>> outline) {

        public Finding(String label, double confidence, double lat, double lon, Explanation explanation) {
            this(label, confidence, lat, lon, explanation, null);
        }
    }
}
