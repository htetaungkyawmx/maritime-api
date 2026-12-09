package com.mdt.maritime.job;

import com.mdt.maritime.common.Errors;
import com.mdt.maritime.image.SatelliteImageRepository;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
class JobService {

    private final JobRepository jobs;
    private final SatelliteImageRepository images;
    private final JobRunner runner;

    void requireImage(UUID imageId) {
        if (!images.existsById(imageId)) {
            throw Errors.notFound("Image", imageId);
        }
    }

    /** Not transactional on purpose: the job must be committed before the worker thread looks for it. */
    JobResponse start(Job job) {
        Job saved = jobs.save(job);
        runner.submit(saved.getId());
        return JobResponse.from(saved);
    }
}
