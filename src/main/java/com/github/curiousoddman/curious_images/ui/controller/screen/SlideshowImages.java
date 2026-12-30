package com.github.curiousoddman.curious_images.ui.controller.screen;

import com.github.curiousoddman.curious_images.model.Media;
import javafx.geometry.Rectangle2D;
import javafx.scene.image.Image;
import javafx.stage.Screen;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Originals for the full-screen view, decoded at screen size: the one on screen and the last few
 * around it, so that stepping back and forth does not wait. To be used on the FX thread only.
 */
class SlideshowImages {
    private static final int KEPT = 4;

    private final Map<String, Image> images = new LinkedHashMap<>(16, 0.75f, true);
    private final int                box    = longestScreenEdge();

    /**
     * The screen-size image, which may still be loading.
     */
    Image screenSize(Media media) {
        String path  = media.getAbsolutePath();
        Image  image = images.get(path);
        if (image == null || image.isError()) {
            image = isReduced(media) ? load(path, box) : load(path, 0);
            images.put(path, image);
            var eldest = images.values()
                               .iterator();
            while (images.size() > KEPT) {
                eldest.next()
                      .cancel(); // has no effect if it has finished loading
                eldest.remove();
            }
        }
        return image;
    }

    /**
     * Whether {@link #screenSize} has fewer pixels than the original.
     */
    boolean isReduced(Media media) {
        Integer width  = media.getWidth();
        Integer height = media.getHeight();
        return width == null || height == null || Math.max(width, height) > box;
    }

    Image fullSize(Media media) {
        return load(media.getAbsolutePath(), 0);
    }

    private static Image load(String path, int box) {
        return new Image(new File(path).toURI()
                                       .toString(), box, box, true, true, true);
    }

    private static int longestScreenEdge() {
        double longest = 0;
        for (Screen screen : Screen.getScreens()) {
            Rectangle2D bounds = screen.getBounds();
            longest = Math.max(longest, Math.max(bounds.getWidth() * screen.getOutputScaleX(),
                    bounds.getHeight() * screen.getOutputScaleY()));
        }
        return (int) Math.ceil(longest);
    }
}
