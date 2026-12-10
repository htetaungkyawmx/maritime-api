package com.mdt.maritime.alert;

import com.mdt.maritime.ais.DarkVesselFound;
import com.mdt.maritime.config.MaritimeProperties;
import com.mdt.maritime.detection.Detection;
import com.mdt.maritime.detection.DetectionSaved;
import com.mdt.maritime.vessel.AlertWanted;
import com.mdt.maritime.vessel.SuspiciousBehaviour;
import com.mdt.maritime.vessel.VesselEvent;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
class AlertService {

    /** Lives may be at risk. */
    private static final Set<String> RESCUE_LABELS = Set.of("person", "life_raft", "capsized_boat");
    /** Normal traffic, not a hazard. */
    private static final Set<String> NO_ALERT = Set.of("vessel");

    private final AlertRepository alerts;
    private final MaritimeProperties props;
    private final ApplicationEventPublisher events;

    @EventListener
    void onDetection(DetectionSaved event) {
        Detection d = event.detection();
        if (d.getConfidence() < props.alertMinConfidence() || NO_ALERT.contains(d.getLabel())) {
            return;
        }
        Alert.Severity severity = RESCUE_LABELS.contains(d.getLabel()) ? Alert.Severity.HIGH : Alert.Severity.MEDIUM;
        String message = String.format(Locale.ROOT, "%s detected at %.4f, %.4f (%.0f%% confidence)",
                d.getLabel(), d.getLat(), d.getLon(), d.getConfidence() * 100);
        Alert saved = alerts.save(new Alert(d, severity, message));
        events.publishEvent(new AlertRaised(AlertResponse.from(saved)));
    }

    private static String message(VesselEvent e) {
        return String.format(Locale.ROOT, "%s: %s%s, MMSI %d (%.0f%% confidence)", e.kindInWords(),
                e.getExplanation().summary(), e.getName() == null ? "" : " — " + e.getName(), e.getMmsi(), e.getConfidence() * 100);
    }

    /** An analyst asked for it: raised however sure the finding is, once. */
    @EventListener
    void onWanted(AlertWanted wanted) {
        VesselEvent e = wanted.event();
        if (alerts.findByEvent_Id(e.getId()).isPresent()) {
            return;
        }
        Alert saved = alerts.save(new Alert(e, Alert.Severity.MEDIUM, message(e)));
        events.publishEvent(new AlertRaised(AlertResponse.from(saved)));
    }

    @EventListener
    void onSuspicious(SuspiciousBehaviour found) {
        VesselEvent e = found.event();
        String message = message(e);
        Optional<Alert> raised = alerts.findByEvent_Id(e.getId());
        if (raised.isPresent()) {
            raised.get().reword(message);
            return;
        }
        // one open alert per ship and kind: a faulty transmitter can jump every minute, and the ship's page lists them all
        if (e.getConfidence() < props.alertMinConfidence() || alerts.openForSameShipAndKind(e.getId())) {
            return;
        }
        Alert saved = alerts.save(new Alert(e, Alert.Severity.MEDIUM, message));
        events.publishEvent(new AlertRaised(AlertResponse.from(saved)));
    }

    @EventListener
    void onDarkVessel(DarkVesselFound event) {
        Detection d = event.detection();
        if (d.getConfidence() < props.alertMinConfidence() || alerts.existsByDetection_IdAndKind(d.getId(), Alert.Kind.DARK_VESSEL)) {
            return;
        }
        String message = String.format(Locale.ROOT, "Vessel with no AIS signal at %.4f, %.4f (%.0f%% confidence): %s",
                d.getLat(), d.getLon(), d.getConfidence() * 100, event.message());
        Alert saved = alerts.save(new Alert(d, Alert.Severity.MEDIUM, Alert.Kind.DARK_VESSEL, message));
        events.publishEvent(new AlertRaised(AlertResponse.from(saved)));
    }
}
