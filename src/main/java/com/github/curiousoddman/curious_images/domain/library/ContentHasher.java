package com.github.curiousoddman.curious_images.domain.library;

import com.github.curiousoddman.curious_images.domain.common.MediaExtensions;
import com.github.curiousoddman.curious_images.domain.dedupe.HashType;
import com.github.curiousoddman.curious_images.domain.dedupe.hasher.FileHasher;
import com.github.curiousoddman.curious_images.domain.dedupe.hasher.PixelHasher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Path;

/**
 * The same fingerprint duplicate detection uses: decoded pixels for photos, file bytes for videos.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ContentHasher {
    private final PixelHasher pixelHasher;
    private final FileHasher  fileHasher;

    public HashType type(String extension) {
        return MediaExtensions.isVideo(extension) ? HashType.FILE : HashType.PIXEL;
    }

    /**
     * @return {@code null} if the file cannot be read or decoded
     */
    public String hash(Path file, String extension, long size) {
        try {
            return type(extension) == HashType.FILE
                    ? fileHasher.hash(0, file, extension, size)
                                .fileHash()
                    : pixelHasher.hash(0, file, extension, size)
                                 .pixelHash();
        } catch (RuntimeException e) {
            log.warn("Could not fingerprint {}", file, e);
            return null;
        }
    }
}
