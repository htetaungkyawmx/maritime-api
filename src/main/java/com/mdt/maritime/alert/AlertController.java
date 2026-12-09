package com.mdt.maritime.alert;

import com.mdt.maritime.common.Errors;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/alerts")
@RequiredArgsConstructor
class AlertController {

    private final AlertRepository alerts;

    @GetMapping
    List<AlertResponse> list(@RequestParam(defaultValue = "false") boolean unacknowledged) {
        List<Alert> found = unacknowledged
                ? alerts.findTop100ByAcknowledgedAtIsNullOrderByCreatedAtDesc()
                : alerts.findTop100ByOrderByCreatedAtDesc();
        return found.stream().map(AlertResponse::from).toList();
    }

    @PostMapping("/{id}/ack")
    AlertResponse acknowledge(@PathVariable UUID id, Principal user) {
        Alert alert = alerts.findById(id).orElseThrow(() -> Errors.notFound("Alert", id));
        alert.acknowledge(user.getName());
        return AlertResponse.from(alerts.save(alert));
    }
}
