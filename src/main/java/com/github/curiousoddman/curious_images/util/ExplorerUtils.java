package com.github.curiousoddman.curious_images.util;

import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Windows-only "Reveal in Explorer" for the media grid's context menu. Per product decision, no
 * cross-platform fallback (Finder/{@code xdg-open}) is implemented — this simply shells out to
 * {@code explorer.exe /select,<path>}.
 */
@Slf4j
@UtilityClass
public class ExplorerUtils {

    /**
     * Opens Windows Explorer with {@code absolutePath} pre-selected/highlighted in its containing
     * folder. A missing/null path is logged and silently ignored.
     */
    public static void revealInExplorer(String absolutePath) {
        if (absolutePath == null) {
            log.warn("revealInExplorer: no path available");
            return;
        }
        Path path = Path.of(absolutePath);
        if (!Files.exists(path)) {
            log.warn("revealInExplorer: file no longer exists: {}", absolutePath);
            return;
        }
        try {
            // Two arguments, the path quoted by us: given "/select,<path>" as one argument, Java puts
            // quotes around the whole of it, which Explorer does not understand (it opens Documents).
            // The quotes are always added because Explorer also splits an unquoted path at commas.
            String quoted = "\"" + path.toAbsolutePath() + "\"";
            log.info("Revealing {} in Explorer", quoted);
            new ProcessBuilder("explorer.exe", "/select,", quoted)
                    .start();
        } catch (IOException e) {
            // explorer.exe can return a non-zero exit code even on success; we don't wait for or
            // check it. An IOException here means the process itself couldn't be started at all.
            log.warn("revealInExplorer: failed to launch explorer.exe for {}", absolutePath, e);
        }
    }
}
