package com.mdt.maritime.vessel;

import com.mdt.maritime.ais.AisImported;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/** Looks for suspicious behaviour once new AIS is stored; a failure here never undoes the import. */
@Slf4j
@Component
@RequiredArgsConstructor
class AfterAisImport {

    private final VesselService vessels;

    @TransactionalEventListener
    void analyse(AisImported event) {
        try {
            VesselService.Analysis a = vessels.analyseImport(event.importId());
            log.info("AIS import {}: {} ships, {} new findings {}", event.importId(), a.ships(), a.added(), a.found());
        } catch (RuntimeException e) {
            log.warn("Could not look for suspicious behaviour after AIS import {}", event.importId(), e);
        }
    }
}
