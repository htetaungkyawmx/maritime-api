package com.mdt.maritime.detection;

import com.mdt.maritime.common.Errors;
import com.mdt.maritime.common.Kml;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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

    /** The same results as KML, for Google Earth, chart plotters and SAR planning tools. */
    @GetMapping("/export.kml")
    ResponseEntity<String> kml(@Valid @ParameterObject @ModelAttribute DetectionFilter filter) {
        PageRequest page = PageRequest.of(0, filter.limitOrDefault(), Sort.by("confidence").descending());
        List<Detection> found = detections.findAll(filter.toSpecification(), page).getContent();
        Kml k = new Kml("Maritime safety detections", "%d results. Confidence is how sure the system is; check before acting."
                .formatted(found.size()))
                .style("alert", "ff3d7aff", 2, "403d7aff")
                .style("vessel", "ffffd47f", 2, "40ffd47f")
                .style("other", "ffdfd3c9", 2, "40dfd3c9");
        for (Detection d : found) {
            String style = d.getLabel().equals("vessel") ? "vessel" : d.getConfidence() >= 0.7 ? "alert" : "other";
            String name = String.format(Locale.ROOT, "%s %.0f%%", d.getLabel().replace('_', ' '), 100 * d.getConfidence());
            StringBuilder why = new StringBuilder(d.getExplanation().summary());
            d.getExplanation().factors().forEach(f -> why.append('\n').append(f.name()).append(": ").append(f.value()));
            why.append("\nSeen ").append(d.getCapturedAt()).append(" UTC; ").append(d.getStatus().name().toLowerCase(Locale.ROOT))
                    .append("; model ").append(d.getModel());
            if (d.getOutline() != null && d.getOutline().size() >= 3) {
                k.polygon(name, why.toString(), style, List.of(d.getOutline()));
            }
            k.point(name, why.toString(), style, d.getLat(), d.getLon());
        }
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"detections.kml\"")
                .contentType(MediaType.parseMediaType(Kml.MEDIA_TYPE)).body(k.build());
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
