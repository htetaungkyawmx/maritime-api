package com.mdt.maritime.ais;

import com.mdt.maritime.common.BoundingBox;
import com.mdt.maritime.common.Errors;
import java.io.IOException;
import java.io.InputStream;
import java.security.Principal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequiredArgsConstructor
class AisController {

    private final AisService ais;
    private final DanishAis danish;

    /** Loads AIS ship positions from a CSV file, then checks the pictures they reach for dark vessels. */
    @PostMapping(path = "/api/v1/ais", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<AisImportResponse> load(@RequestParam MultipartFile file, Principal user) throws IOException {
        String name = file.getOriginalFilename();
        try (InputStream raw = file.getInputStream();
             InputStream in = AisFiles.isZip(name) ? AisFiles.firstCsv(raw) : raw) {
            return ResponseEntity.status(HttpStatus.CREATED).body(ais.load(name, in, user.getName()));
        } catch (AisCsv.Unreadable e) {
            throw Errors.badRequest(e.getMessage());
        }
    }

    /**
     * Fetches real AIS for a picture in Danish waters from the Danish Maritime Authority, keeping only the positions
     * near the picture within an hour of it. Downloads about 600 MB per day file, so this takes a few minutes.
     */
    @PostMapping("/api/v1/images/{id}/ais/danish")
    ResponseEntity<List<AisImportResponse>> loadDanish(@PathVariable UUID id, Principal user) throws IOException {
        return ResponseEntity.status(HttpStatus.CREATED).body(danish.loadFor(id, user.getName()));
    }

    record DanishDay(LocalDate day, double minLon, double minLat, double maxLon, double maxLat) {
    }

    /**
     * Fetches a whole UTC day of real AIS in one area of Danish waters from the Danish Maritime Authority, one report
     * per ship a minute, for ships' behaviour. Downloads about 600 MB, so this takes a few minutes.
     */
    @PostMapping("/api/v1/ais/danish")
    ResponseEntity<AisImportResponse> loadDanishDay(@RequestBody DanishDay body, Principal user) throws IOException {
        if (body == null || body.day() == null) {
            throw Errors.badRequest("Give the day and the area: day, minLon, minLat, maxLon, maxLat");
        }
        BoundingBox area = new BoundingBox(body.minLon(), body.minLat(), body.maxLon(), body.maxLat());
        return ResponseEntity.status(HttpStatus.CREATED).body(danish.loadDay(body.day(), area, user.getName()));
    }

    @GetMapping("/api/v1/ais")
    List<AisImportResponse> recent() {
        return ais.recent();
    }

    /** Which vessels in the picture report themselves over AIS, which do not, and the AIS ships in the picture's area. */
    @GetMapping("/api/v1/images/{id}/ais")
    AisMatcher.Result check(@PathVariable UUID id) {
        return ais.check(id);
    }
}
