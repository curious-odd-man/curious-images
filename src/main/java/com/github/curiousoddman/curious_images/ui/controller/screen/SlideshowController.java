package com.github.curiousoddman.curious_images.ui.controller.screen;

import com.github.curiousoddman.curious_images.dbobj.tables.records.MediaPhotoRecord;
import com.github.curiousoddman.curious_images.dbobj.tables.records.ThumbnailRecord;
import com.github.curiousoddman.curious_images.domain.common.MediaRotationService;
import com.github.curiousoddman.curious_images.domain.library.MissingMediaService;
import com.github.curiousoddman.curious_images.model.Media;
import com.github.curiousoddman.curious_images.model.ViewContext;
import com.github.curiousoddman.curious_images.model.bundle.SlideshowBundle;
import com.github.curiousoddman.curious_images.persistence.ThumbnailRepository;
import com.github.curiousoddman.curious_images.ui.util.GridContextMenu;
import com.github.curiousoddman.curious_images.ui.util.MediaActions;
import com.github.curiousoddman.curious_images.util.async.CancellationToken;
import com.github.curiousoddman.curious_images.util.async.Flow;
import javafx.animation.FadeTransition;
import javafx.animation.PauseTransition;
import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.StackPane;
import javafx.util.Duration;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.io.File;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.ResourceBundle;
import java.util.Set;

import static com.sun.javafx.util.Utils.runOnFxThread;

/**
 * Controller for the slideshow overlay.
 * <p>
 * Responsibilities:
 * <ul>
 *   <li>Show the thumbnail immediately, then cross-fade to the full-res image once loaded.</li>
 *   <li>Show a warning badge when the source file is not found on disk.</li>
 *   <li>Left/right navigation (mouse buttons + keyboard arrows).</li>
 *   <li>Scroll-to-zoom around the cursor, drag-to-pan.</li>
 *   <li>Right-click context menu: rotate (see {@link MediaRotationService}) / reveal in Explorer.</li>
 *   <li>Auto-hide navigation controls after 2 s of mouse inactivity.</li>
 *   <li>Close on Esc or the ✕ button.</li>
 * </ul>
 * <p>
 * Must be prototype-scoped because each call to {@code FxmlLoader.load()} should
 * produce a fresh controller instance with its own state.
 */
@Lazy
@Slf4j
@Component
@Scope("prototype")
@RequiredArgsConstructor
public class SlideshowController implements Initializable {

    // ── Dependencies ────────────────────────────────────────────────────────
    private final ThumbnailRepository thumbnailRepository;
    private final GridContextMenu     gridContextMenu;
    private final MediaActions        mediaActions;
    private final MissingMediaService missingMediaService;
    @FXML
    public        StackPane           imagesPane;

    // ── FXML nodes ──────────────────────────────────────────────────────────
    @FXML
    private StackPane rootPane;
    @FXML
    private ImageView thumbnailImageView;
    @FXML
    private ImageView fullImageView;
    @FXML
    private Label     fileNotFoundPathLabel;

    @FXML
    private Button prevButton;
    @FXML
    private Button nextButton;
    @FXML
    private Label  photoNameLabel;
    @FXML
    private Label  counterLabel;
    @FXML
    private Label  zoomLabel;
    @FXML
    private Button closeButton;

    // ── Slideshow state ─────────────────────────────────────────────────────
    private List<Media> slideshowMedia;
    private int         currentIndex;
    private ViewContext viewContext;

    // ── Zoom / pan state ────────────────────────────────────────────────────
    private static final double ZOOM_MIN  = 0.5;
    private static final double ZOOM_MAX  = 10.0;
    private static final double ZOOM_STEP = 0.12; // fraction per scroll tick

    private double zoomFactor = 1.0;
    private double translateX = 0.0;
    private double translateY = 0.0;
    private double dragStartX;
    private double dragStartY;
    private double dragOriginX;
    private double dragOriginY;

    /**
     * Rotation degrees derived from EXIF orientation (0, 90, 180, 270).
     */
    private double currentRotation = 0.0;


    private final PauseTransition zoomLabelTimer = new PauseTransition(Duration.seconds(1));

    // ── Images ──────────────────────────────────────────────────────────────
    private final CancellationToken photoLoads = new CancellationToken();
    private       SlideshowImages   images;
    private       FadeTransition    fadeOut;
    private       FadeTransition    fadeIn;
    private       boolean           fullSizeRequested;

    // ── Placeholder for missing thumbnail ───────────────────────────────────
    private Image noImageAvailable;

    // ────────────────────────────────────────────────────────────────────────
    // Initializable
    // ────────────────────────────────────────────────────────────────────────

    @Override
    public void initialize(URL location, ResourceBundle resources) {
        noImageAvailable = new Image(getClass().getResourceAsStream("/img/noimage.png"));
        images = new SlideshowImages();

        for (ImageView iv : new ImageView[]{thumbnailImageView, fullImageView}) {
            iv.setPreserveRatio(true);
            iv.fitWidthProperty()
              .bind(imagesPane.widthProperty());
            iv.fitHeightProperty()
              .bind(imagesPane.heightProperty());
        }

        setupZoomAndPan();
        setupKeyboard();
        setupButtons();
        setupContextMenu();
    }

    // ────────────────────────────────────────────────────────────────────────
    // Public API — called by LibraryController immediately after FXML load
    // ────────────────────────────────────────────────────────────────────────

    /**
     * Seeds the slideshow with the media list and opens the image at {@code startIndex}.
     * Must be called on the FX thread after {@link #initialize} has run.
     */
    public void initSlideshow(SlideshowBundle bundle) {
        this.slideshowMedia = new ArrayList<>(bundle.getMediaRecords());
        this.viewContext = bundle.getViewContext();
        this.currentIndex = bundle.getStartIndex();
        showPhoto(currentIndex);
        rootPane.requestFocus();
    }

    // ────────────────────────────────────────────────────────────────────────
    // Navigation
    // ────────────────────────────────────────────────────────────────────────

    private void showPhoto(int index) {
        if (slideshowMedia == null || slideshowMedia.isEmpty()) {
            return;
        }
        fileNotFoundPathLabel.setVisible(false);

        // Clamp
        index = Math.max(0, Math.min(index, slideshowMedia.size() - 1));
        currentIndex = index;

        Media media = slideshowMedia.get(index);

        // Reset zoom/pan and rotation for each new media
        resetZoomPan();

        // Update UI labels
        photoNameLabel.setText(media.getFilename());
        counterLabel.setText((index + 1) + " / " + slideshowMedia.size());
        prevButton.setDisable(index == 0);
        nextButton.setDisable(index == slideshowMedia.size() - 1);

        stopFades();
        fullSizeRequested = false;
        thumbnailImageView.setImage(null);
        thumbnailImageView.setOpacity(1.0);
        fullImageView.setImage(null);
        fullImageView.setOpacity(0.0);

        String absolutePath = media.getAbsolutePath();
        Image  original     = absolutePath == null || !media.isPhoto() ? null : images.screenSize(media);
        if (original != null && original.getProgress() >= 1.0 && !original.isError()) {
            showOriginal(media, original, false); // preloaded: no need for the thumbnail
        } else if (original != null) {
            original.progressProperty()
                    .addListener((obs, oldVal, newVal) -> {
                        // Only apply if the user hasn't navigated away
                        if (newVal.doubleValue() >= 1.0 && !original.isError() && isCurrent(media)
                                && fullImageView.getImage() == null) {
                            showOriginal(media, original, true);
                        }
                    });
            // thumbnail stays visible if the file exists but cannot be decoded
        }

        // The database and the disk are asked off the FX thread
        Flow.begin()
            .cancelledBy(photoLoads.cancelAndSnapshot())
            .bg(() -> {
                boolean present = absolutePath != null && new File(absolutePath).isFile();
                missingMediaService.report(Map.of(media.getId(), present));
                return new Lookup(thumbnailRepository.findByMediaId(media.getId())
                                                     .orElse(null), present);
            })
            .fx(lookup -> {
                if (fullImageView.getImage() == null) {
                    thumbnailImageView.setImage(loadThumbnailImage(lookup.thumbnail()));
                }
                if (!lookup.present()) {
                    fileNotFoundPathLabel.setText("File not found on disk\n"
                            + (absolutePath != null ? absolutePath : "(path unknown)"));
                    fileNotFoundPathLabel.setVisible(true);
                }
            })
            .run();
    }

    private record Lookup(ThumbnailRecord thumbnail, boolean present) {}

    private boolean isCurrent(Media media) {
        return currentIndex < slideshowMedia.size() && slideshowMedia.get(currentIndex) == media;
    }

    private void showOriginal(Media media, Image original, boolean fade) {
        fullImageView.setImage(original);
        if (media.isPhoto()) {
            rotateIfNeeded(media.photo()
                                .getOrientation());
        }
        if (fade) {
            crossFadeToFull();
        } else {
            thumbnailImageView.setOpacity(0.0);
            fullImageView.setOpacity(1.0);
        }
        runOnFxThread(() -> rootPane.requestFocus());
        preloadNeighbours();
    }

    private void preloadNeighbours() {
        for (int index : new int[]{currentIndex + 1, currentIndex - 1}) {
            if (index >= 0 && index < slideshowMedia.size()) {
                Media media = slideshowMedia.get(index);
                if (media.isPhoto() && media.getAbsolutePath() != null) {
                    images.screenSize(media);
                }
            }
        }
    }

    /**
     * Zooming in needs all the pixels; swaps them in once they are decoded.
     */
    private void loadFullSize() {
        Media media = slideshowMedia.get(currentIndex);
        if (fullSizeRequested || fullImageView.getImage() == null || !images.isReduced(media)) {
            return;
        }
        fullSizeRequested = true;
        Image full = images.fullSize(media);
        full.progressProperty()
            .addListener((obs, oldVal, newVal) -> {
                if (newVal.doubleValue() >= 1.0 && !full.isError() && isCurrent(media)) {
                    fullImageView.setImage(full);
                }
            });
    }

    /**
     * Takes a removed item out of the show and moves on to its neighbour.
     */
    private void drop(Media media) {
        slideshowMedia.remove(media);
        if (slideshowMedia.isEmpty()) {
            closeSlideshow();
            return;
        }
        showPhoto(currentIndex);
        rootPane.requestFocus();
    }

    private void crossFadeToFull() {
        fadeOut = new FadeTransition(Duration.millis(250), thumbnailImageView);
        fadeOut.setToValue(0.0);

        fadeIn = new FadeTransition(Duration.millis(250), fullImageView);
        fadeIn.setToValue(1.0);

        fadeOut.play();
        fadeIn.play();
    }

    private void stopFades() {
        if (fadeOut != null) {
            fadeOut.stop();
            fadeIn.stop();
        }
    }

    private void navigate(int delta) {
        log.info("Navigate {}", delta);
        int next = currentIndex + delta;
        if (next >= 0 && next < slideshowMedia.size()) {
            showPhoto(next);
        }
    }

    // ────────────────────────────────────────────────────────────────────────
    // Zoom / pan
    // ────────────────────────────────────────────────────────────────────────

    private void setupZoomAndPan() {
        // Scroll to zoom around cursor
        imagesPane.setOnScroll(e -> {
            if (e.getDeltaY() == 0) {
                return;
            }
            double oldZoom = zoomFactor;
            double delta   = e.getDeltaY() > 0 ? (1 + ZOOM_STEP) : (1 / (1 + ZOOM_STEP));
            double newZoom = Math.max(ZOOM_MIN, Math.min(ZOOM_MAX, oldZoom * delta));
            if (newZoom == oldZoom) {
                return;
            }

            double mouseX = e.getX() - imagesPane.getWidth() / 2.0;
            double mouseY = e.getY() - imagesPane.getHeight() / 2.0;

            double scaleRatio = newZoom / oldZoom;

            translateX = scaleRatio * translateX + (1 - scaleRatio) * mouseX;
            translateY = scaleRatio * translateY + (1 - scaleRatio) * mouseY;

            zoomFactor = newZoom;
            applyTransform(true);
            if (zoomFactor > 1.0) {
                loadFullSize();
            }
            log.info("zoom={} tx={} ty={}", zoomFactor, translateX, translateY);
            e.consume();
        });

        // Drag to pan (only when zoomed in)
        imagesPane.setOnMousePressed(e -> {
            log.info("Mouse pressed {}", e);
            if (e.isPrimaryButtonDown()) {
                dragStartX = e.getSceneX();
                dragStartY = e.getSceneY();
                dragOriginX = translateX;
                dragOriginY = translateY;
            }
        });

        imagesPane.setOnMouseDragged(e -> {
            log.info("Mouse dragged {}", e);
            if (zoomFactor <= 1.0) {
                return; // nothing to pan
            }
            translateX = dragOriginX + (e.getSceneX() - dragStartX);
            translateY = dragOriginY + (e.getSceneY() - dragStartY);
            applyTransform(false);
        });
    }

    private void applyTransform(boolean isZoomChanged) {
        double fitWidth = fullImageView.getLayoutBounds()
                                       .getWidth();
        double tx = (zoomFactor <= 1.0) ? 0 : clampTranslate(translateX, zoomFactor, imagesPane.getWidth(), fitWidth);
        double fitHeight = fullImageView.getLayoutBounds()
                                        .getHeight();
        double ty = (zoomFactor <= 1.0) ? 0 : clampTranslate(translateY, zoomFactor, imagesPane.getHeight(), fitHeight);

        for (ImageView iv : new ImageView[]{thumbnailImageView, fullImageView}) {
            iv.setScaleX(zoomFactor);
            iv.setScaleY(zoomFactor);
            iv.setTranslateX(tx);
            iv.setTranslateY(ty);
        }

        if (isZoomChanged) {
            int pct = (int) Math.round(zoomFactor * 100);
            zoomLabel.setText(pct + "%  ");
            zoomLabel.setOpacity(1);

            zoomLabelTimer.stop();
            zoomLabelTimer.setOnFinished(e -> {
                FadeTransition fadeOut = new FadeTransition(Duration.millis(250), zoomLabel);
                fadeOut.setFromValue(1);
                fadeOut.setToValue(0);
                fadeOut.play();
            });
            zoomLabelTimer.playFromStart();
        }
    }

    /**
     * Clamps translation so the image never shows empty space when zoomed in past the pane edges.
     */
    private static double clampTranslate(double translate, double zoom, double paneSize, double imageSize) {
        double scaledSize = imageSize * zoom;
        if (scaledSize <= paneSize) {
            return 0; // image fits inside pane; centre it
        }
        double maxShift = (scaledSize - paneSize) / 2.0;
        return Math.max(-maxShift, Math.min(maxShift, translate));
    }

    private void resetZoomPan() {
        zoomFactor = 1.0;
        translateX = 0.0;
        translateY = 0.0;
        currentRotation = 0.0;
        // Clear rotation on both views; thumbnail is pre-rotated so always 0
        thumbnailImageView.setRotate(0);
        fullImageView.setRotate(0);
        applyTransform(false);
    }

    private void rotateIfNeeded(Integer orientationDegrees) {
        log.info("EXIF orientation raw value: {}", orientationDegrees);

        currentRotation = Objects.requireNonNullElse(orientationDegrees, 0.0)
                                 .intValue();
        fullImageView.setRotate(currentRotation);

        // For 90/270° rotations the image logical width/height are swapped relative to
        // the pixel dimensions, so we need to swap the fit bindings so the image still
        // fills the pane correctly and zoom/pan clamping uses the right dimensions.
        boolean sideways = (currentRotation == 90.0 || currentRotation == 270.0);
        fullImageView.fitWidthProperty()
                     .unbind();
        fullImageView.fitHeightProperty()
                     .unbind();
        if (sideways) {
            fullImageView.fitWidthProperty()
                         .bind(imagesPane.heightProperty());
            fullImageView.fitHeightProperty()
                         .bind(imagesPane.widthProperty());
        } else {
            fullImageView.fitWidthProperty()
                         .bind(imagesPane.widthProperty());
            fullImageView.fitHeightProperty()
                         .bind(imagesPane.heightProperty());
        }
    }

    // ────────────────────────────────────────────────────────────────────────
    // Keyboard
    // ────────────────────────────────────────────────────────────────────────

    private void setupKeyboard() {
        rootPane.sceneProperty()
                .addListener((obs, oldScene, newScene) -> {
                    if (newScene != null) {
                        newScene.setOnKeyPressed(e -> {
                            if (e.getCode() == KeyCode.LEFT || e.getCode() == KeyCode.KP_LEFT) {
                                navigate(-1);
                                e.consume();
                            } else if (e.getCode() == KeyCode.RIGHT || e.getCode() == KeyCode.KP_RIGHT) {
                                navigate(1);
                                e.consume();
                            } else if (e.getCode() == KeyCode.DELETE && !slideshowMedia.isEmpty()) {
                                Media media = slideshowMedia.get(currentIndex);
                                mediaActions.delete(rootPane, Set.of(media.getId()), viewContext, () -> drop(media));
                                e.consume();
                            } else if (e.getCode() == KeyCode.ESCAPE) {
                                closeSlideshow();
                                e.consume();
                            }
                        });
                    }
                });
        rootPane.requestFocus();
    }

    // ────────────────────────────────────────────────────────────────────────
    // Buttons
    // ────────────────────────────────────────────────────────────────────────

    private void setupButtons() {
        prevButton.setOnAction(e -> navigate(-1));
        nextButton.setOnAction(e -> navigate(1));
        closeButton.setOnAction(e -> closeSlideshow());
    }

    private void closeSlideshow() {
        // The slideshow is shown as a modal dialog stage — close its window.
        rootPane.getScene()
                .getWindow()
                .hide();
    }

    // ────────────────────────────────────────────────────────────────────────
    // Context menu — rotate / reveal in Explorer
    // ────────────────────────────────────────────────────────────────────────

    /**
     * Built fresh on every right-click (not held as a field) so the (rarely-shown) slideshow
     * overlay doesn't keep a {@link ContextMenu} instance around for its whole lifetime, mirroring
     * {@code PhotoCellController}/{@code DuplicatesController}.
     */
    private void setupContextMenu() {
        rootPane.setOnContextMenuRequested(e -> {
            if (slideshowMedia == null || slideshowMedia.isEmpty()) {
                return;
            }
            Media media = slideshowMedia.get(currentIndex);
            gridContextMenu.show(media, rootPane, e, viewContext, () -> drop(media));
        });
    }

    /**
     * Rotates the currently-displayed media. The DB write + AI-data wipe (see
     * {@link MediaRotationService}) runs off the FX thread; once it's done, this media's
     * in-memory {@link MediaPhotoRecord#getOrientation()} is updated and the full-res view is
     * re-rotated immediately, without waiting for the async thumbnail regeneration job to finish.
     */


    // ────────────────────────────────────────────────────────────────────────
    // Helpers
    // ────────────────────────────────────────────────────────────────────────
    private Image loadThumbnailImage(ThumbnailRecord thumbnail) {
        return getImage(thumbnail, noImageAvailable);
    }

    static Image getImage(ThumbnailRecord thumbnail, Image noImageAvailable) {
        if (thumbnail != null && thumbnail.getCachePath() != null) {
            File file = new File(thumbnail.getCachePath());
            if (file.isFile()) {
                return new Image(file.toURI()
                                     .toString(), 0, 0, true, true, true);
            }
        }
        return noImageAvailable;
    }
}
