package com.mdt.maritime.alert;

import com.mdt.maritime.config.MaritimeProperties;
import com.mdt.maritime.detection.Detection;
import com.mdt.maritime.detection.DetectionSaved;
import java.util.Locale;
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
}
