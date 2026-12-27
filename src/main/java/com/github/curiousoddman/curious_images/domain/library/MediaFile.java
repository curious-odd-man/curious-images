package com.github.curiousoddman.curious_images.domain.library;

/**
 * @param hash content fingerprint as used by duplicate detection, or {@code null} if none was taken
 */
public record MediaFile(long id, Long folderId, String path, String filename, String extension, long size,
                        String hash) {
}
