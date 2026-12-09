package com.mdt.maritime.job;

import com.mdt.maritime.ai.AiEngine;
import com.mdt.maritime.common.FileStorage;
import com.mdt.maritime.image.SatelliteImage;
import com.mdt.maritime.image.SatelliteImageRepository;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
class JobRunner {

    private final ThreadPoolTaskExecutor jobExecutor;
    private final JobRepository jobs;
    private final SatelliteImageRepository images;
    private final AiEngine ai;
    private final FileStorage storage;
    private final JobResultWriter results;

    void submit(UUID jobId) {
        jobExecutor.execute(() -> run(jobId));
    }

    /** Jobs cut off by a restart start again. Assumes one running copy of this server. */
    @EventListener(ApplicationReadyEvent.class)
    void resumeUnfinished() {
        jobs.findByStatusIn(List.of(Job.Status.QUEUED, Job.Status.RUNNING)).forEach(job -> submit(job.getId()));
    }

    private void run(UUID jobId) {
        try {
            Job job = jobs.findById(jobId).orElseThrow();
            job.start();
            jobs.save(job);
            SatelliteImage image = images.findById(job.getImageId()).orElseThrow();
            List<AiEngine.Finding> findings = switch (job.getType()) {
                case DETECT -> ai.detect(image);
                case SEARCH -> ai.search(image, job.getQueryText(),
                        job.getReferencePaths().stream().map(storage::path).toList());
            };
            results.complete(job, image, findings);
        } catch (Exception e) {
            log.error("Job {} failed", jobId, e);
            jobs.findById(jobId).ifPresent(job -> {
                job.fail(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                jobs.save(job);
            });
        }
    }
}
