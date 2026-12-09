package com.mdt.maritime.ais;

import com.mdt.maritime.job.ImageAnalysed;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Checks pictures against AIS once their detections are stored, and again when AIS data that reaches them is loaded.
 * Runs after the work that triggered it has committed: a failure here never undoes a detection or an import.
 */
@Slf4j
@Component
@RequiredArgsConstructor
class DarkVesselAlerts {

    private final AisService ais;

    @TransactionalEventListener
    void afterAnalysis(ImageAnalysed event) {
        check(event.imageId());
    }

    @TransactionalEventListener
    void afterImport(AisImported event) {
        try {
            ais.picturesCoveredBy(event.importId()).forEach(this::check);
        } catch (RuntimeException e) {
            log.warn("Could not look for dark vessels after AIS import {}", event.importId(), e);
        }
    }

    private void check(UUID imageId) {
        try {
            ais.raiseAlerts(imageId);
        } catch (RuntimeException e) {
            log.warn("Could not check image {} against AIS", imageId, e);
        }
    }
}
