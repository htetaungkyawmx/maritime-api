package com.mdt.maritime.job;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Job {

    public enum Type { DETECT, SEARCH }

    public enum Status { QUEUED, RUNNING, SUCCEEDED, FAILED }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    private UUID imageId;
    @Enumerated(EnumType.STRING)
    private Type type;
    @Enumerated(EnumType.STRING)
    private Status status = Status.QUEUED;
    private String queryText;
    @JdbcTypeCode(SqlTypes.JSON)
    private List<String> referencePaths = List.of();
    private String error;
    private Instant createdAt = Instant.now();
    private Instant startedAt;
    private Instant finishedAt;

    public static Job detect(UUID imageId) {
        Job job = new Job();
        job.imageId = imageId;
        job.type = Type.DETECT;
        return job;
    }

    public static Job search(UUID imageId, String text, List<String> referencePaths) {
        Job job = new Job();
        job.imageId = imageId;
        job.type = Type.SEARCH;
        job.queryText = text;
        job.referencePaths = referencePaths;
        return job;
    }

    void start() {
        status = Status.RUNNING;
        startedAt = Instant.now();
    }

    void succeed() {
        status = Status.SUCCEEDED;
        finishedAt = Instant.now();
    }

    void fail(String message) {
        status = Status.FAILED;
        error = message;
        finishedAt = Instant.now();
    }
}
