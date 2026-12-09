package com.mdt.maritime.common;

import com.mdt.maritime.config.MaritimeProperties;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Component
public class FileStorage {

    private static final Set<String> ALLOWED = Set.of("tif", "tiff", "png", "jpg", "jpeg");

    private final Path dir;

    FileStorage(MaritimeProperties props) throws IOException {
        this.dir = Files.createDirectories(props.uploadDir().toAbsolutePath().normalize());
    }

    /**
     * Saves under a generated name, so the client's file name can never choose the path.
     * Returns that name, not a full path, so stored files still resolve if the folder moves.
     */
    public String save(MultipartFile file) {
        if (file.isEmpty()) {
            throw Errors.badRequest("Uploaded file is empty");
        }
        String ext = StringUtils.getFilenameExtension(file.getOriginalFilename());
        ext = ext == null ? "" : ext.toLowerCase(Locale.ROOT);
        if (!ALLOWED.contains(ext)) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                    "File type not supported. Allowed: " + String.join(", ", ALLOWED.stream().sorted().toList()));
        }
        String name = UUID.randomUUID() + "." + ext;
        try {
            file.transferTo(dir.resolve(name));
        } catch (IOException e) {
            throw new UncheckedIOException("Could not store upload", e);
        }
        return name;
    }

    /** A new, unused name for a file the server makes itself, e.g. a downloaded picture. */
    public String newName(String ext) {
        if (!ALLOWED.contains(ext)) {
            throw new IllegalArgumentException("Not a picture type: " + ext);
        }
        return UUID.randomUUID() + "." + ext;
    }

    public Path path(String name) {
        return dir.resolve(name);
    }

    public void delete(String name) {
        try {
            Files.deleteIfExists(path(name));
        } catch (IOException e) {
            throw new UncheckedIOException("Could not delete upload", e);
        }
    }
}
