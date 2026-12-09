package com.mdt.maritime.image;

import com.mdt.maritime.common.Errors;
import com.mdt.maritime.common.FileStorage;
import com.mdt.maritime.detection.Detection;
import com.mdt.maritime.detection.DetectionRepository;
import java.awt.Color;
import java.time.Duration;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/detections")
@RequiredArgsConstructor
class CloseUpController {

    private final DetectionRepository detections;
    private final SatelliteImageRepository images;
    private final FileStorage storage;

    /**
     * The satellite picture around a detection, as a PNG, so it can be checked by eye.
     *
     * @param size  width and height in pixels, 64 to 640
     * @param color colour of the corner marks as six hex digits, to match the map
     */
    @GetMapping("/{id}/closeup")
    ResponseEntity<byte[]> closeUp(@PathVariable UUID id, @RequestParam(defaultValue = "320") int size,
                                   @RequestParam(defaultValue = "5cc8ff") String color) {
        if (size < CloseUp.MIN_SIZE || size > CloseUp.MAX_SIZE) {
            throw Errors.badRequest("size must be between " + CloseUp.MIN_SIZE + " and " + CloseUp.MAX_SIZE);
        }
        if (!color.matches("[0-9a-fA-F]{6}")) {
            throw Errors.badRequest("color must be six hex digits, like ff7a3d");
        }
        Detection d = detections.findById(id).orElseThrow(() -> Errors.notFound("Detection", id));
        SatelliteImage image = images.findById(d.getImageId()).orElseThrow(() -> Errors.notFound("Image", d.getImageId()));
        byte[] png = CloseUp.png(storage.path(image.getStoredPath()), image, d.getLat(), d.getLon(), d.getOutline(),
                        new Color(Integer.parseInt(color, 16)), size)
                .orElseThrow(() -> Errors.notFound("Close-up", id));
        // A detection's place and picture never change, so the browser may keep it.
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG)
                .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePrivate()).body(png);
    }
}
