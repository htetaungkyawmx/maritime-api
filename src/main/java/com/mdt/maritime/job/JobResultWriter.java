package com.mdt.maritime.job;

import com.mdt.maritime.ai.AiEngine;
import com.mdt.maritime.detection.Detection;
import com.mdt.maritime.detection.DetectionRepository;
import com.mdt.maritime.detection.DetectionSaved;
import com.mdt.maritime.image.SatelliteImage;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
class JobResultWriter {

    private final JobRepository jobs;
    private final DetectionRepository detections;
    private final AiEngine ai;
    private final ApplicationEventPublisher events;

    /** All detections and the SUCCEEDED status commit together, so a retried job never leaves duplicates. */
    @Transactional
    public void complete(Job job, SatelliteImage image, List<AiEngine.Finding> findings) {
        for (AiEngine.Finding finding : findings) {
            Detection saved = detections.save(new Detection(job.getId(), image, finding,
                    finding.model() != null ? finding.model() : ai.modelName()));
            events.publishEvent(new DetectionSaved(saved));
        }
        job.succeed();
        jobs.save(job);
        events.publishEvent(new ImageAnalysed(image.getId()));
    }
}
