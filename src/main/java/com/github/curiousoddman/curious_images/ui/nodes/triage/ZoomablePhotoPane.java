package com.github.curiousoddman.curious_images.ui.nodes.triage;

import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.Region;
import javafx.scene.shape.Rectangle;

/**
 * Shows one photo fitted into whatever space it gets, with rotation, zoom and pan. Zoomed content
 * is clipped to the pane.
 */
public class ZoomablePhotoPane extends Region {
    private final ImageView view = new ImageView();
    private final Rectangle clip = new Rectangle();

    private Runnable onImageSizeChanged = () -> {};
    private double rotation;
    private double zoom = 1;
    /**
     * Offset from the centre, as a fraction of the pane size, so panes of any size pan alike.
     */
    private double panX;
    private double panY;

    public ZoomablePhotoPane() {
        view.setPreserveRatio(true);
        view.setSmooth(true);
        getChildren().add(view);
        setClip(clip);
        setMinSize(0, 0);
    }

    public void show(Image image, double rotationDegrees) {
        view.setImage(image);
        rotation = rotationDegrees;
        imageSizeChanged();
        if (image != null && image.getProgress() < 1) {
            // Loading in the background: its size is known only at the end
            image.progressProperty()
                 .addListener((obs, old, progress) -> {
                     if (progress.doubleValue() >= 1 && view.getImage() == image) {
                         imageSizeChanged();
                     }
                 });
        }
    }

    public void setOnImageSizeChanged(Runnable listener) {
        onImageSizeChanged = listener;
    }

    /** Width / height as displayed; 4:3 while there is nothing to measure. */
    public double aspect() {
        Image image = view.getImage();
        if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0) {
            return 4.0 / 3;
        }
        double aspect = image.getWidth() / image.getHeight();
        return sideways() ? 1 / aspect : aspect;
    }

    private void imageSizeChanged() {
        requestLayout();
        onImageSizeChanged.run();
    }

    private boolean sideways() {
        return Math.abs(rotation % 180) == 90;
    }

    public Image image() {
        return view.getImage();
    }

    public void setView(double newZoom, double newPanX, double newPanY) {
        zoom = newZoom;
        panX = newPanX;
        panY = newPanY;
        requestLayout();
    }

    @Override
    protected void layoutChildren() {
        double width  = getWidth();
        double height = getHeight();
        clip.setWidth(width);
        clip.setHeight(height);

        // A photo turned by 90 or 270 degrees has to fit the pane with its sides swapped
        boolean sideways = sideways();
        view.setFitWidth(sideways ? height : width);
        view.setFitHeight(sideways ? width : height);
        view.setRotate(rotation);
        view.setScaleX(zoom);
        view.setScaleY(zoom);

        double w = view.getLayoutBounds()
                       .getWidth();
        double h = view.getLayoutBounds()
                       .getHeight();
        view.relocate((width - w) / 2 + panX * width, (height - h) / 2 + panY * height);
    }
}
