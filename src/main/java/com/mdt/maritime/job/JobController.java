package com.mdt.maritime.job;

import com.mdt.maritime.common.Errors;
import com.mdt.maritime.common.FileStorage;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
class JobController {

    private static final int MAX_REFERENCES = 5;

    private final JobService service;
    private final JobRepository jobs;
    private final FileStorage storage;

    record CreateJob(@NotNull UUID imageId) {
    }

    record SearchForm(@NotNull UUID imageId, @Size(max = 200) String text, List<MultipartFile> references) {
    }

    @PostMapping("/jobs")
    ResponseEntity<JobResponse> create(@Valid @RequestBody CreateJob body) {
        service.requireImage(body.imageId());
        return accepted(service.start(Job.detect(body.imageId())));
    }

    @GetMapping("/jobs/{id}")
    JobResponse get(@PathVariable UUID id) {
        return jobs.findById(id).map(JobResponse::from).orElseThrow(() -> Errors.notFound("Job", id));
    }

    @PostMapping(path = "/searches", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<JobResponse> search(@Valid @ModelAttribute SearchForm form) {
        List<MultipartFile> files = form.references() == null ? List.of()
                : form.references().stream().filter(f -> !f.isEmpty()).toList();
        String text = form.text() == null || form.text().isBlank() ? null : form.text().strip();
        if (text == null && files.isEmpty()) {
            throw Errors.badRequest("Give a text description, at least one reference image, or both");
        }
        if (files.size() > MAX_REFERENCES) {
            throw Errors.badRequest("At most " + MAX_REFERENCES + " reference images");
        }
        service.requireImage(form.imageId());
        List<String> paths = files.stream().map(storage::save).toList();
        return accepted(service.start(Job.search(form.imageId(), text, paths)));
    }

    private static ResponseEntity<JobResponse> accepted(JobResponse job) {
        return ResponseEntity.accepted().location(URI.create("/api/v1/jobs/" + job.id())).body(job);
    }
}
