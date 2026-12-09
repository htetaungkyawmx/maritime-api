package com.mdt.maritime.job;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

public record JobResponse(UUID id, UUID imageId, Job.Type type, Job.Status status, String queryText, String error,
                          Instant createdAt, Instant startedAt, Instant finishedAt, Long processingMs) {

    public static JobResponse from(Job j) {
        Long ms = j.getStartedAt() == null || j.getFinishedAt() == null ? null
                : Duration.between(j.getStartedAt(), j.getFinishedAt()).toMillis();
        return new JobResponse(j.getId(), j.getImageId(), j.getType(), j.getStatus(), j.getQueryText(), j.getError(),
                j.getCreatedAt(), j.getStartedAt(), j.getFinishedAt(), ms);
    }
}
