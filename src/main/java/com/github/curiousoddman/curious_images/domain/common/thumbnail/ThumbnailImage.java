package com.github.curiousoddman.curious_images.domain.common.thumbnail;

import javafx.scene.image.Image;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

import static com.github.curiousoddman.curious_images.ui.controller.custom.GridController.MAX_THUMBNAIL_DECODE_SIZE;

/**
 * Thumbnail of one grid entry, decoded only when a tile asks for it. Decoded images are shared
 * through a bounded least-recently-used cache, so memory does not grow with the number of media
 * in the grid.
 */
public class ThumbnailImage {
    static final int CACHE_SIZE = 500;

    private static final Map<String, Image> CACHE = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Image> eldest) {
            return size() > CACHE_SIZE;
        }
    };

    private volatile String  path;
    private volatile boolean unavailable;

    /**
     * @param path cached thumbnail file, or {@code null} if it is not generated yet
     */
    public ThumbnailImage(String path) {
        this.path = path;
    }

    public void setPath(String newPath) {
        synchronized (CACHE) {
            CACHE.remove(newPath); // the file may have been regenerated
        }
        path = newPath;
        unavailable = false;
    }

    /**
     * No thumbnail can be shown: the file is gone or could not be decoded.
     */
    public void setUnavailable() {
        unavailable = true;
    }

    /**
     * Still waiting for a thumbnail.
     */
    public boolean isPending() {
        return path == null && !unavailable;
    }

    public boolean isUnavailable() {
        return unavailable;
    }

    public String path() {
        return path;
    }

    public Image get() {
        String current = path;
        if (current == null) {
            return null;
        }
        synchronized (CACHE) {
            return CACHE.computeIfAbsent(current, p -> new Image(new File(p).toURI()
                                                                            .toString(),
                    MAX_THUMBNAIL_DECODE_SIZE, MAX_THUMBNAIL_DECODE_SIZE, true, true, true));
        }
    }
}
