package com.mdt.maritime.image;

import com.mdt.maritime.common.BoundingBox;
import com.mdt.maritime.common.Errors;
import com.mdt.maritime.common.FileStorage;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/images")
@RequiredArgsConstructor
class ImageController {

    private final SatelliteImageRepository images;
    private final FileStorage storage;

    /** The four location fields may be left out for a GeoTIFF, which carries its own location. */
    record UploadForm(@NotNull MultipartFile file, @NotNull Sensor sensor, @NotNull Instant capturedAt,
                      Double minLon, Double minLat, Double maxLon, Double maxLat,
                      String provider, @DecimalMin("0") @DecimalMax("100") Double cloudCoverPct) {

        BoundingBox locationOrNull() {
            long given = Stream.of(minLon, minLat, maxLon, maxLat).filter(Objects::nonNull).count();
            if (given == 0) {
                return null;
            }
            if (given < 4) {
                throw Errors.badRequest("Give all of minLon, minLat, maxLon and maxLat, or none of them");
            }
            return new BoundingBox(minLon, minLat, maxLon, maxLat);
        }
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<ImageResponse> upload(@Valid @ModelAttribute UploadForm form) {
        BoundingBox box = form.locationOrNull();
        String stored = storage.save(form.file());
        if (box == null) {
            box = GeoTiff.locate(storage.path(stored)).orElseThrow(() -> {
                storage.delete(stored);
                return Errors.badRequest("This file does not contain its location. Give minLon, minLat, maxLon and maxLat");
            });
        }
        SatelliteImage image = images.save(SatelliteImage.builder()
                .filename(form.file().getOriginalFilename())
                .storedPath(stored)
                .sizeBytes(form.file().getSize())
                .sensor(form.sensor())
                .provider(form.provider())
                .cloudCoverPct(form.cloudCoverPct())
                .capturedAt(form.capturedAt())
                .minLon(box.minLon()).minLat(box.minLat()).maxLon(box.maxLon()).maxLat(box.maxLat())
                .createdAt(Instant.now())
                .build());
        return ResponseEntity.created(URI.create("/api/v1/images/" + image.getId())).body(ImageResponse.from(image));
    }

    @GetMapping
    List<ImageResponse> latest() {
        return images.findTop100ByOrderByCreatedAtDesc().stream().map(ImageResponse::from).toList();
    }

    @GetMapping("/{id}")
    ImageResponse get(@PathVariable UUID id) {
        return ImageResponse.from(find(id));
    }

    @GetMapping("/{id}/preview")
    ResponseEntity<byte[]> preview(@PathVariable UUID id) {
        byte[] png = Preview.png(storage.path(find(id).getStoredPath())).orElseThrow(() -> Errors.notFound("Preview", id));
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG)
                .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePrivate()).body(png);
    }

    private SatelliteImage find(UUID id) {
        return images.findById(id).orElseThrow(() -> Errors.notFound("Image", id));
    }
}
