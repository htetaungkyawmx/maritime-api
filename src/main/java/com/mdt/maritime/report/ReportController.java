package com.mdt.maritime.report;

import com.mdt.maritime.alert.AlertRepository;
import com.mdt.maritime.alert.AlertResponse;
import com.mdt.maritime.common.Errors;
import com.mdt.maritime.common.GeoJson.FeatureCollection;
import com.mdt.maritime.detection.Detection;
import com.mdt.maritime.detection.DetectionRepository;
import com.mdt.maritime.detection.DetectionView;
import com.mdt.maritime.drift.DriftPredictionRepository;
import com.mdt.maritime.drift.DriftResponse;
import com.mdt.maritime.image.ImageResponse;
import com.mdt.maritime.image.SatelliteImage;
import com.mdt.maritime.image.SatelliteImageRepository;
import com.mdt.maritime.job.JobRepository;
import com.mdt.maritime.job.JobResponse;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Everything known about one satellite image, for the rescue team. */
@RestController
@RequestMapping("/api/v1/reports")
@RequiredArgsConstructor
class ReportController {

    private final SatelliteImageRepository images;
    private final JobRepository jobs;
    private final DetectionRepository detections;
    private final DriftPredictionRepository predictions;
    private final AlertRepository alerts;

    record Report(Instant generatedAt, boolean containsMockData, ImageResponse image, List<JobResponse> jobs,
                  FeatureCollection<DetectionView> detections, List<DriftResponse> drift, List<AlertResponse> alerts) {
    }

    @GetMapping("/{imageId}")
    Report report(@PathVariable UUID imageId) {
        SatelliteImage image = images.findById(imageId).orElseThrow(() -> Errors.notFound("Image", imageId));
        List<Detection> found = detections.findByImageIdOrderByConfidenceDesc(imageId);
        return new Report(Instant.now(),
                found.stream().anyMatch(d -> d.getModel().startsWith("mock")),
                ImageResponse.from(image),
                jobs.findByImageIdOrderByCreatedAt(imageId).stream().map(JobResponse::from).toList(),
                new FeatureCollection<>(found.stream().map(DetectionView::feature).toList()),
                predictions.findByDetectionIdInOrderByCreatedAtDesc(found.stream().map(Detection::getId).toList())
                        .stream().map(DriftResponse::brief).toList(),
                alerts.findByDetection_ImageIdOrderByCreatedAt(imageId).stream().map(AlertResponse::from).toList());
    }
}
