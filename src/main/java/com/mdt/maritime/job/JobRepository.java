package com.mdt.maritime.job;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface JobRepository extends JpaRepository<Job, UUID> {
    List<Job> findByStatusIn(Collection<Job.Status> statuses);

    List<Job> findByImageIdOrderByCreatedAt(UUID imageId);
}
