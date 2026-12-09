package com.mdt.maritime.ais;

import java.io.IOException;
import java.io.InputStream;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequiredArgsConstructor
class AisController {

    private final AisService ais;

    /** Loads AIS ship positions from a CSV file, then checks the pictures they reach for dark vessels. */
    @PostMapping(path = "/api/v1/ais", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<AisImportResponse> load(@RequestParam MultipartFile file, Principal user) throws IOException {
        try (InputStream in = file.getInputStream()) {
            return ResponseEntity.status(HttpStatus.CREATED).body(ais.load(file.getOriginalFilename(), in, user.getName()));
        }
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
