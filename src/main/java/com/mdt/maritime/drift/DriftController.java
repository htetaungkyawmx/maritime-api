package com.mdt.maritime.drift;

import com.mdt.maritime.common.Errors;
import com.mdt.maritime.detection.Detection;
import com.mdt.maritime.detection.DetectionRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/detections/{id}/drift")
@RequiredArgsConstructor
class DriftController {

    private final DetectionRepository detections;
    private final DriftPredictionRepository predictions;
    private final DriftService drift;

    /** Leave out all four wind and current values to have them looked up hour by hour. */
    record DriftRequest(@NotNull @Min(1) @Max(72) Integer hours,
                        @DecimalMin("0") @DecimalMax("100") Double windSpeedMps,
                        @DecimalMin("0") @DecimalMax("360") Double windFromDeg,
                        @DecimalMin("0") @DecimalMax("10") Double currentSpeedMps,
                        @DecimalMin("0") @DecimalMax("360") Double currentTowardDeg) {

        Conditions enteredOrNull() {
            long given = Stream.of(windSpeedMps, windFromDeg, currentSpeedMps, currentTowardDeg)
                    .filter(Objects::nonNull).count();
            if (given == 0) {
                return null;
            }
            if (given < 4) {
                throw Errors.badRequest("Give all four wind and current values, or none to look them up");
            }
            return new Conditions(windSpeedMps, windFromDeg, currentSpeedMps, currentTowardDeg);
        }
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    DriftResponse predict(@PathVariable UUID id, @Valid @RequestBody DriftRequest body) {
        Detection d = detections.findById(id).orElseThrow(() -> Errors.notFound("Detection", id));
        Conditions entered = body.enteredOrNull();
        DriftService.Outcome outcome;
        try {
            outcome = drift.predict(d.getLabel(), d.getLat(), d.getLon(), d.getConfidence(), d.getCapturedAt(),
                    body.hours(), entered);
        } catch (WeatherSource.Unavailable e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    e.getMessage() + ". Enter wind and current by hand instead.");
        }
        return DriftResponse.from(predictions.save(new DriftPrediction(d, body.hours(), outcome.source(), outcome.result(), outcome.spread())));
    }

    @GetMapping
    List<DriftResponse> history(@PathVariable UUID id) {
        if (!detections.existsById(id)) {
            throw Errors.notFound("Detection", id);
        }
        return predictions.findByDetectionIdInOrderByCreatedAtDesc(List.of(id)).stream().map(DriftResponse::from).toList();
    }
}
