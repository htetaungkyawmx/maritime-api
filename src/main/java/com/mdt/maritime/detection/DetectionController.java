package com.mdt.maritime.detection;

import com.mdt.maritime.common.Errors;
import com.mdt.maritime.common.GeoJson.Feature;
import com.mdt.maritime.common.GeoJson.FeatureCollection;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.security.Principal;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/detections")
@RequiredArgsConstructor
class DetectionController {

    private final DetectionRepository detections;

    record Review(@NotNull Detection.Status status, @Size(max = 500) String note) {
    }

    @GetMapping
    FeatureCollection<DetectionView> list(@Valid @ParameterObject @ModelAttribute DetectionFilter filter) {
        PageRequest page = PageRequest.of(0, filter.limitOrDefault(), Sort.by("confidence").descending());
        return new FeatureCollection<>(detections.findAll(filter.toSpecification(), page)
                .map(DetectionView::feature).getContent());
    }

    @GetMapping("/{id}")
    Feature<DetectionView> get(@PathVariable UUID id) {
        return DetectionView.feature(find(id));
    }

    @PatchMapping("/{id}")
    Feature<DetectionView> review(@PathVariable UUID id, @Valid @RequestBody Review body, Principal user) {
        if (body.status() == Detection.Status.UNVERIFIED) {
            throw Errors.badRequest("status must be CONFIRMED or REJECTED");
        }
        Detection detection = find(id);
        detection.review(body.status(), user.getName(), body.note());
        return DetectionView.feature(detections.save(detection));
    }

    private Detection find(UUID id) {
        return detections.findById(id).orElseThrow(() -> Errors.notFound("Detection", id));
    }
}
