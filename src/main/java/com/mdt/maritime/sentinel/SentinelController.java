package com.mdt.maritime.sentinel;

import com.mdt.maritime.common.BoundingBox;
import com.mdt.maritime.image.ImageResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Real Sentinel-1 radar pictures: find the ones of an area, then bring one in to analyse. */
@RestController
@RequestMapping("/api/v1/sentinel")
@RequiredArgsConstructor
class SentinelController {

    private final SentinelService sentinel;

    record ImportRequest(@NotBlank String sceneId, @NotNull Double minLon, @NotNull Double minLat,
                         @NotNull Double maxLon, @NotNull Double maxLat) {
    }

    /** Pictures of the area (at most 20 km across) from the last {@code days} days, newest first. */
    @GetMapping("/scenes")
    List<SentinelService.SceneResponse> scenes(@RequestParam String bbox, @RequestParam(defaultValue = "14") int days) {
        return sentinel.search(BoundingBox.parse(bbox), days);
    }

    /** Cuts the area out of one picture and adds it to the dashboard; start a detection job on it next. */
    @PostMapping("/imports")
    ResponseEntity<ImageResponse> importArea(@Valid @RequestBody ImportRequest body) {
        ImageResponse image = sentinel.importArea(body.sceneId(),
                new BoundingBox(body.minLon(), body.minLat(), body.maxLon(), body.maxLat()));
        return ResponseEntity.created(URI.create("/api/v1/images/" + image.id())).body(image);
    }
}
