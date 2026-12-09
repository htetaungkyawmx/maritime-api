package com.mdt.maritime.job;

import java.util.UUID;

/** Published when a picture's detections are stored, inside the same transaction. */
public record ImageAnalysed(UUID imageId) {
}
