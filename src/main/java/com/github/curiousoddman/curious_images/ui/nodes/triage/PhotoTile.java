package com.github.curiousoddman.curious_images.ui.nodes.triage;

import javafx.scene.Cursor;
import javafx.scene.control.Label;
import javafx.scene.layout.StackPane;
import lombok.Getter;

/** One draggable photo of a {@link FitTilesPane}, with a frame that shows keyboard focus. */
public class PhotoTile extends StackPane {
    static final double FRAME = 3;

    @Getter
    private final ZoomablePhotoPane photo = new ZoomablePhotoPane();

    public PhotoTile(boolean missing) {
        getChildren().add(photo);
        if (missing) {
            Label badge = new Label("File missing");
            badge.setMouseTransparent(true);
            badge.getStyleClass().add("missing-badge");
            getChildren().add(badge);
        }
        setCursor(Cursor.MOVE); // says "this can be dragged"
        setFocusTraversable(true);
        getStyleClass().add("triage-tile");
        photo.setOnImageSizeChanged(() -> {
            if (getParent() != null) {
                ((FitTilesPane) getParent()).requestLayout();
            }
        });
    }

    /** Width / height of the photo as displayed. */
    double aspect() {
        return photo.aspect();
    }
}
