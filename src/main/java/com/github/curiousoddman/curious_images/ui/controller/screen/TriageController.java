package com.github.curiousoddman.curious_images.ui.controller.screen;

import com.github.curiousoddman.curious_images.dbobj.tables.records.CustomAlbumPhotoRecord;
import com.github.curiousoddman.curious_images.domain.common.thumbnail.ThumbnailUtils;
import com.github.curiousoddman.curious_images.domain.shortcuts.ShortcutRegistry;
import com.github.curiousoddman.curious_images.event.model.CustomAlbumUpdatedEvent;
import com.github.curiousoddman.curious_images.event.model.ThumbnailsReadyEvent;
import com.github.curiousoddman.curious_images.model.GridCellData;
import com.github.curiousoddman.curious_images.model.PhotoRefinementState;
import com.github.curiousoddman.curious_images.model.ShortcutAction;
import com.github.curiousoddman.curious_images.persistence.CustomAlbumPhotoRepository;
import com.github.curiousoddman.curious_images.persistence.MediaRepository;
import com.github.curiousoddman.curious_images.persistence.SceneGroupRepository;
import com.github.curiousoddman.curious_images.ui.controller.services.PhotoGridManager;
import com.github.curiousoddman.curious_images.ui.nodes.triage.ZoomablePhotoPane;
import com.github.curiousoddman.curious_images.ui.styles.CssClasses;
import com.github.curiousoddman.curious_images.util.async.Flow;
import javafx.event.ActionEvent;
import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.scene.Node;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Slider;
import javafx.scene.control.ToggleButton;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.io.File;
import com.github.curiousoddman.curious_images.domain.library.MissingMediaService;
import com.github.curiousoddman.curious_images.ui.nodes.triage.FitTilesPane;
import com.github.curiousoddman.curious_images.ui.nodes.triage.PhotoTile;
import com.github.curiousoddman.curious_images.ui.util.GridContextMenu;
import javafx.scene.control.Tooltip;
import javafx.util.Duration;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Controller for {@code triage.fxml} — triage mode (album-refinement-feature-spec.md §5): a
 * focused review flow through {@code Unassigned} photos, one scene group at a time, via
 * drag-to-corner or a digit-key shortcut. Opened as a modal {@link Stage} by
 * {@code CustomAlbumController} (see {@link PersonDetailController#onBrowseFaces} for the same
 * load-into-a-new-Stage pattern).
 */
@Slf4j
@Component
@Lazy
@RequiredArgsConstructor
public class TriageController implements Initializable {

    private static final double DRAG_PREVIEW  = 160.0;
    private static final double GRID_ZOOM_MIN = 0.3;
    private static final double GRID_ZOOM_MAX = 4.0;
    private static final double VIEW_ZOOM_MAX = 8.0;
    private static final double ZOOM_STEP     = 1.15;
    /**
     * Originals are decoded no larger than this, to bound memory.
     */
    private static final int    DECODE_SIZE   = 3000;
    private static final int    IMAGE_CACHE   = 12;

    private final PhotoGridManager           photoGridManager;
    private final MediaRepository            mediaRepository;
    private final CustomAlbumPhotoRepository customAlbumPhotoRepository;
    private final SceneGroupRepository       sceneGroupRepository;
    private final ShortcutRegistry           shortcutRegistry;
    private final ApplicationEventPublisher  eventPublisher;
    private final ThumbnailUtils             thumbnailUtils;
    private final MissingMediaService        missingMediaService;
    private final GridContextMenu            gridContextMenu;

    @FXML
    public BorderPane   root;
    @FXML
    public ToggleButton gridModeToggle;
    @FXML
    public ToggleButton fullModeToggle;
    @FXML
    public ToggleButton carouselModeToggle;
    @FXML
    public Slider       carouselSlider;
    @FXML
    public ScrollPane   gridScrollPane;
    @FXML
    public BorderPane   viewerPane;
    @FXML
    public HBox         viewerPhotosBox;
    @FXML
    public Button       previousButton;
    @FXML
    public Button       nextButton;
    @FXML
    public Label        viewerCounterLabel;
    @FXML
    public HBox         assignButtonsBox;
    @FXML
    public HBox         assignOthersButtonsBox;
    @FXML
    public Label        headerTitleLabel;
    @FXML
    public Label        progressLabel;
    @FXML
    public Button       nextGroupButton;
    @FXML
    public Label        shortcutHintLabel;
    @FXML
    public FitTilesPane tilesPane;
    @FXML
    public GridPane     dragTargetsGrid;
    @FXML
    public StackPane    targetTopLeft;
    @FXML
    public StackPane    targetTopRight;
    @FXML
    public StackPane    targetBottomLeft;
    @FXML
    public StackPane    targetBottomRight;

    private Stage stage;

    private long       albumId;
    private List<Long> pendingGroupIds = List.of();
    private int        groupIndex;
    private long       currentGroupId;

    /**
     * Photos of the current group that still need a decision, in display order.
     */
    private final Map<Long, GridCellData>       remaining = new LinkedHashMap<>();
    private final Map<Long, PhotoTile>          tiles     = new HashMap<>();

    private final Map<String, Image> originals = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Image> eldest) {
            return size() > IMAGE_CACHE;
        }
    };

    private final List<ZoomablePhotoPane> viewerPanes = new ArrayList<>();
    private       int                     activeIndex;
    private       int                     windowStart;
    private       double                  zoom        = 1;
    private       double                  panX;
    private       double                  panY;
    private       double                  panStartX;
    private       double                  panStartY;
    private       int                     loadGeneration;

    public void setStage(Stage stage) {
        this.stage = stage;
    }

    @Override
    public void initialize(URL location, ResourceBundle resources) {
        wireDragTarget(targetTopLeft, PhotoRefinementState.RATHER_NO);
        wireDragTarget(targetBottomLeft, PhotoRefinementState.NO);
        wireDragTarget(targetTopRight, PhotoRefinementState.RATHER_YES);
        wireDragTarget(targetBottomRight, PhotoRefinementState.YES);

        originals.clear();
        gridScrollPane.viewportBoundsProperty()
                      .addListener((_, _, viewport) -> tilesPane.setViewport(viewport));

        buildAssignButtons();
        carouselSlider.valueProperty()
                      .addListener((_, _, _) -> {
                          if (carouselModeToggle.isSelected()) {
                              renderViewer();
                          }
                      });
        previousButton.setOnAction(_ -> move(-1));
        nextButton.setOnAction(_ -> move(1));
        root.addEventFilter(KeyEvent.KEY_PRESSED, this::onKeyPressed);
        root.addEventFilter(ScrollEvent.SCROLL, this::onScroll);
        updateHint();
    }

    public void init(long albumId) {
        this.albumId = albumId;
        Flow.begin()
            .bg(() -> sceneGroupRepository.findGroupIdsWithUnassignedPhotos(albumId))
            .fx(groupIds -> {
                pendingGroupIds = groupIds;
                groupIndex = 0;
                loadCurrentGroup();
            })
            .report("Could not open triage");
    }

    private void loadCurrentGroup() {
        remaining.clear();
        tilesPane.getChildren()
                 .clear();
        tiles.clear();
        tilesPane.setZoom(1);
        activeIndex = 0;
        windowStart = 0;
        resetZoom();
        int generation = ++loadGeneration;

        if (groupIndex >= pendingGroupIds.size()) {
            finishTriage();
            return;
        }
        currentGroupId = pendingGroupIds.get(groupIndex);
        progressLabel.setText("Group " + (groupIndex + 1) + " of " + pendingGroupIds.size());
        nextGroupButton.setVisible(false);
        nextGroupButton.setManaged(false);
        renderViewer();

        long groupId = currentGroupId;
        Flow.begin()
            .bg(() -> {
                List<CustomAlbumPhotoRecord> rows = customAlbumPhotoRepository.findUnassignedByAlbumAndGroup(albumId, groupId);
                List<Long> photoIds = rows.stream()
                                          .map(CustomAlbumPhotoRecord::getPhotoId)
                                          .toList();
                Map<Long, GridCellData> dataById = photoGridManager.createData(mediaRepository.findMediaByIdIn(photoIds))
                                                                   .stream()
                                                                   .collect(Collectors.toMap(GridCellData::mediaId, d -> d));
                return new LoadedGroup(rows, dataById);
            })
            .fx(loaded -> {
                if (generation == loadGeneration) {
                    renderGroup(loaded.rows(), loaded.dataById());
                }
            })
            .report("Could not load the group");
    }

    private record LoadedGroup(List<CustomAlbumPhotoRecord> rows, Map<Long, GridCellData> dataById) {}

    private void renderGroup(List<CustomAlbumPhotoRecord> rows, Map<Long, GridCellData> dataById) {
        for (CustomAlbumPhotoRecord row : rows) {
            GridCellData data = dataById.get(row.getPhotoId());
            if (data != null) {
                remaining.put(row.getPhotoId(), data);
            }
        }
        if (remaining.isEmpty()) {
            // Nothing left Unassigned in this group (e.g. re-entering triage after a manual edit
            // elsewhere already resolved it) — skip straight to the next one.
            advanceGroup();
            return;
        }
        // Built once all are known: how large to decode them depends on how many there are
        int decodeSize = remaining.size() <= 4 ? 2000 : remaining.size() <= 24 ? 1200 : 700;
        remaining.forEach((photoId, data) -> {
            PhotoTile tile = buildDraggableTile(photoId, data, decodeSize);
            tiles.put(photoId, tile);
            tilesPane.getChildren()
                     .add(tile);
        });
        renderViewer();
    }

    private PhotoTile buildDraggableTile(long photoId, GridCellData data, int decodeSize) {
        PhotoTile         tile  = new PhotoTile(missingMediaService.isMissing(photoId));
        ZoomablePhotoPane photo = tile.getPhoto();
        showBestImage(photo, data, decodeSize);

        Tooltip tooltip = new Tooltip(data.tooltipText());
        tooltip.getStyleClass()
               .add("monospace-text");
        tooltip.setShowDelay(Duration.millis(500));
        Tooltip.install(tile, tooltip);

        photo.setOnMousePressed(_ -> tile.requestFocus()); // shortcuts act on the focused tile
        makeDraggable(photo, photoId);
        tile.setOnContextMenuRequested(e -> gridContextMenu.show(data.media(), tile, e, null, null));
        tile.setOnKeyPressed(e -> {
            PhotoRefinementState mapped = stateForShortcutEvent(e, TRIAGE_SHORTCUT_STATES);
            if (mapped == null) {
                mapped = stateForShortcutEvent(e, VIEWER_SHORTCUT_STATES);
            }
            if (mapped != null) {
                applyState(photoId, mapped, false);
                e.consume();
            }
        });
        return tile;
    }

    private void makeDraggable(Node node, long photoId) {
        node.setOnDragDetected(e -> {
            if (e.isControlDown()) {
                return; // Ctrl+drag pans a zoomed photo
            }
            var              db      = node.startDragAndDrop(TransferMode.MOVE);
            ClipboardContent content = new ClipboardContent();
            content.putString(String.valueOf(photoId));
            db.setContent(content);
            GridCellData data = remaining.get(photoId);
            if (node instanceof ZoomablePhotoPane && data != null && data.image() != null) {
                SnapshotParameters parameters = new SnapshotParameters();
                ImageView          preview    = new ImageView(data.image());
                preview.setPreserveRatio(true);
                preview.setFitWidth(DRAG_PREVIEW);
                preview.setFitHeight(DRAG_PREVIEW);
                db.setDragView(preview.snapshot(parameters, null));
            }
            node.getStyleClass()
                .add(CssClasses.DRAGGING_TILE);
            showDragTargets();
            e.consume();
        });
        node.setOnDragDone(e -> {
            node.getStyleClass()
                .remove(CssClasses.DRAGGING_TILE);
            hideDragTargets();
            e.consume();
        });
    }

    // ── Full screen / carousel ──────────────────────────────────────────────

    @FXML
    public void onModeChanged(ActionEvent event) {
        ((ToggleButton) event.getSource()).setSelected(true); // one mode is always active
        boolean grid = gridModeToggle.isSelected();
        gridScrollPane.setVisible(grid);
        gridScrollPane.setManaged(grid);
        viewerPane.setVisible(!grid);
        viewerPane.setManaged(!grid);
        carouselSlider.setVisible(carouselModeToggle.isSelected());
        carouselSlider.setManaged(carouselModeToggle.isSelected());
        resetZoom();
        updateHint();
        renderViewer();
        root.requestFocus();
    }

    private void renderViewer() {
        if (!viewerPane.isVisible()) {
            return;
        }
        List<GridCellData> photos = List.copyOf(remaining.values());
        viewerPhotosBox.getChildren()
                       .clear();
        viewerPanes.clear();

        boolean empty = photos.isEmpty();
        assignButtonsBox.setDisable(empty);
        assignOthersButtonsBox.setDisable(empty);
        previousButton.setDisable(empty);
        nextButton.setDisable(empty);
        if (empty) {
            viewerCounterLabel.setText("");
            return;
        }

        int slots = fullModeToggle.isSelected() ? 1 : (int) Math.round(carouselSlider.getValue());
        int shown = Math.min(slots, photos.size());
        activeIndex = Math.clamp(activeIndex, 0, photos.size() - 1);
        windowStart = Math.clamp(windowStart, Math.max(0, activeIndex - shown + 1), activeIndex);
        windowStart = Math.min(windowStart, photos.size() - shown);

        for (int i = windowStart; i < windowStart + shown; i++) {
            viewerPhotosBox.getChildren()
                           .add(buildViewerSlot(photos.get(i), i, shown > 1));
        }

        previousButton.setDisable(activeIndex == 0);
        nextButton.setDisable(activeIndex == photos.size() - 1);
        String name = photos.get(activeIndex)
                            .media()
                            .getFilename();
        viewerCounterLabel.setText("Photo " + (activeIndex + 1) + " of " + photos.size()
                + (shown > 1 ? "  (showing " + (windowStart + 1) + "–" + (windowStart + shown) + ")" : "")
                + "  ·  " + name);
    }

    private Node buildViewerSlot(GridCellData data, int index, boolean highlight) {
        ZoomablePhotoPane pane = new ZoomablePhotoPane();
        viewerPanes.add(pane);
        showBestImage(pane, data, DECODE_SIZE);
        pane.setView(zoom, panX, panY);
        makeDraggable(pane, data.mediaId());
        pane.setOnMousePressed(e -> {
            panStartX = e.getX() / pane.getWidth() - panX;
            panStartY = e.getY() / pane.getHeight() - panY;
        });
        pane.setOnMouseDragged(e -> {
            if (e.isControlDown() && zoom > 1) {
                double limit = (zoom - 1) / 2;
                panX = Math.clamp(e.getX() / pane.getWidth() - panStartX, -limit, limit);
                panY = Math.clamp(e.getY() / pane.getHeight() - panStartY, -limit, limit);
                applyZoom();
            }
        });
        pane.setOnMouseClicked(_ -> {
            if (activeIndex != index) {
                activeIndex = index;
                renderViewer();
            }
        });

        StackPane frame = new StackPane(pane);
        frame.setStyle("-fx-padding: 4; -fx-border-width: 3; -fx-border-color: "
                + (highlight && index == activeIndex ? "#2979FF" : "transparent") + ";");
        frame.setMinSize(0, 0);
        frame.setPrefWidth(0); // equal share of the width, whatever the photo's size
        HBox.setHgrow(frame, Priority.ALWAYS);
        return frame;
    }

    /** The thumbnail at once, replaced by the original as soon as that has decoded. */
    private void showBestImage(ZoomablePhotoPane pane, GridCellData data, int decodeSize) {
        Image thumbnail = data.image();
        pane.show(thumbnail, 0); // thumbnails are already upright

        String path = data.media()
                          .getAbsolutePath();
        if (path == null || data.isVideo() || !new File(path).isFile()) {
            return;
        }
        Image original = originals.computeIfAbsent(decodeSize + " " + path,
                _ -> new Image(new File(path).toURI()
                                             .toString(), decodeSize, decodeSize, true, true, true));
        Integer degrees  = data.media()
                               .getRotationDegrees();
        double  rotation = degrees == null ? 0 : degrees;
        if (original.getProgress() >= 1) {
            if (!original.isError()) {
                pane.show(original, rotation);
            }
            return;
        }
        original.progressProperty()
                .addListener((_, _, progress) -> {
                    // Formats JavaFX cannot decode (e.g. RAW) end in an error: keep the thumbnail
                    if (progress.doubleValue() >= 1 && !original.isError()) {
                        pane.show(original, rotation);
                    }
                });
    }

    private void move(int delta) {
        int next = Math.clamp(activeIndex + delta, 0, Math.max(0, remaining.size() - 1));
        if (next != activeIndex) {
            activeIndex = next;
            resetZoom();
            renderViewer();
        }
    }

    private void onKeyPressed(KeyEvent event) {
        if (event.getCode() == KeyCode.ESCAPE) {
            onClose();
            event.consume();
            return;
        }
        if (!viewerPane.isVisible()) {
            return;
        }
        if (event.getCode() == KeyCode.LEFT) {
            move(-1);
            event.consume();
        } else if (event.getCode() == KeyCode.RIGHT) {
            move(1);
            event.consume();
        } else {
            PhotoRefinementState state = stateForShortcutEvent(event, VIEWER_SHORTCUT_STATES);
            if (state != null) {
                applyToActive(state, false);
                event.consume();
            }
        }
    }

    private void onScroll(ScrollEvent event) {
        if (!event.isControlDown() || event.getDeltaY() == 0) {
            return;
        }
        double factor = event.getDeltaY() > 0 ? ZOOM_STEP : 1 / ZOOM_STEP;
        if (viewerPane.isVisible()) {
            zoom = Math.clamp(zoom * factor, 1, VIEW_ZOOM_MAX);
            double limit = (zoom - 1) / 2;
            panX = Math.clamp(panX, -limit, limit);
            panY = Math.clamp(panY, -limit, limit);
            applyZoom();
        } else {
            tilesPane.setZoom(Math.clamp(tilesPane.zoom() * factor, GRID_ZOOM_MIN, GRID_ZOOM_MAX));
        }
        event.consume(); // otherwise the grid scrolls while zooming
    }

    private void resetZoom() {
        zoom = 1;
        panX = 0;
        panY = 0;
        applyZoom();
    }

    private void applyZoom() {
        viewerPanes.forEach(p -> p.setView(zoom, panX, panY));
    }

    private void buildAssignButtons() {
        assignButtonsBox.getChildren()
                        .clear();
        assignOthersButtonsBox.getChildren()
                              .clear();
        assignOthersButtonsBox.getChildren()
                              .add(new Label("And mark the others No:"));
        for (PhotoRefinementState state : List.of(PhotoRefinementState.NO, PhotoRefinementState.RATHER_NO,
                PhotoRefinementState.RATHER_YES, PhotoRefinementState.YES)) {
            assignButtonsBox.getChildren()
                            .add(assignButton(state, state.getDisplayLabel(), false));
            assignOthersButtonsBox.getChildren()
                                  .add(assignButton(state, state.getDisplayLabel() + " + others No", true));
        }
    }

    private Button assignButton(PhotoRefinementState state, String text, boolean othersNo) {
        Button button = new Button(text);
        button.getStyleClass()
              .add(CssClasses.STATE_BADGE_PREFIX + state.getCssSuffix());
        button.setFocusTraversable(false);
        button.setOnAction(_ -> applyToActive(state, othersNo));
        return button;
    }

    private void applyToActive(PhotoRefinementState state, boolean othersNo) {
        List<Long> ids = List.copyOf(remaining.keySet());
        if (activeIndex < ids.size()) {
            applyState(ids.get(activeIndex), state, othersNo);
        }
    }

    private void updateHint() {
        boolean grid = gridModeToggle.isSelected();
        List<ShortcutAction> actions = grid
                ? List.of(ShortcutAction.TRIAGE_MARK_NO, ShortcutAction.TRIAGE_MARK_RATHER_NO,
                ShortcutAction.TRIAGE_MARK_RATHER_YES, ShortcutAction.TRIAGE_MARK_YES)
                : List.of(ShortcutAction.VIEWER_MARK_NO, ShortcutAction.VIEWER_MARK_RATHER_NO,
                ShortcutAction.VIEWER_MARK_RATHER_YES, ShortcutAction.VIEWER_MARK_YES);
        List<String> keys = actions.stream()
                                   .map(a -> shortcutRegistry.resolve(a)
                                                             .getDisplayText())
                                   .toList();
        shortcutHintLabel.setText((grid ? "Drag a photo to a corner, or click it and press — " : "Drag to a corner, or press — ")
                + "No: " + keys.get(0) + "  Rather No: " + keys.get(1)
                + "  Rather Yes: " + keys.get(2) + "  Yes: " + keys.get(3)
                + (grid ? "  ·  Ctrl+scroll: photo size" : "  ·  Arrows: previous/next  ·  Ctrl+scroll: zoom  ·  Ctrl+drag: pan"));
    }

    @EventListener
    public void onThumbnailReady(ThumbnailsReadyEvent event) {
        thumbnailUtils.updateThumbnails(remaining::get, data -> {
            PhotoTile tile = tiles.get(data.mediaId());
            // Never replaces the original, if that is shown already
            if (tile != null && tile.getPhoto().image() == null) {
                tile.getPhoto()
                    .show(data.image(), 0);
            }
        }, event);
    }

    private static final Map<ShortcutAction, PhotoRefinementState> TRIAGE_SHORTCUT_STATES = Map.of(
            ShortcutAction.TRIAGE_MARK_RATHER_NO, PhotoRefinementState.RATHER_NO,
            ShortcutAction.TRIAGE_MARK_NO, PhotoRefinementState.NO,
            ShortcutAction.TRIAGE_MARK_RATHER_YES, PhotoRefinementState.RATHER_YES,
            ShortcutAction.TRIAGE_MARK_YES, PhotoRefinementState.YES);

    private static final Map<ShortcutAction, PhotoRefinementState> VIEWER_SHORTCUT_STATES = Map.of(
            ShortcutAction.VIEWER_MARK_NO, PhotoRefinementState.NO,
            ShortcutAction.VIEWER_MARK_RATHER_NO, PhotoRefinementState.RATHER_NO,
            ShortcutAction.VIEWER_MARK_RATHER_YES, PhotoRefinementState.RATHER_YES,
            ShortcutAction.VIEWER_MARK_YES, PhotoRefinementState.YES);

    /**
     * Matches the pressed key against each action's current (possibly user-rebound) binding.
     */
    private PhotoRefinementState stateForShortcutEvent(KeyEvent event,
                                                       Map<ShortcutAction, PhotoRefinementState> shortcuts) {
        for (var entry : shortcuts.entrySet()) {
            if (shortcutRegistry.resolve(entry.getKey())
                                .match(event)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private void wireDragTarget(StackPane target, PhotoRefinementState state) {
        String activeClass = CssClasses.DRAG_TARGET_ACTIVE_PREFIX + state.getCssSuffix();
        target.setOnDragOver(e -> {
            if (e.getDragboard()
                 .hasString()) {
                e.acceptTransferModes(TransferMode.MOVE);
                if (!target.getStyleClass()
                           .contains(CssClasses.DRAG_TARGET_ACTIVE)) {
                    target.getStyleClass()
                          .addAll(CssClasses.DRAG_TARGET_ACTIVE, activeClass);
                }
            }
            e.consume();
        });
        target.setOnDragExited(e -> {
            target.getStyleClass()
                  .removeAll(CssClasses.DRAG_TARGET_ACTIVE, activeClass);
            e.consume();
        });
        target.setOnDragDropped(e -> {
            String string = e.getDragboard()
                             .getString();
            target.getStyleClass()
                  .removeAll(CssClasses.DRAG_TARGET_ACTIVE, activeClass);
            if (string != null) {
                applyState(Long.parseLong(string), state, false);
            }
            e.setDropCompleted(true);
            e.consume();
        });
    }

    private void showDragTargets() {
        dragTargetsGrid.setVisible(true);
        dragTargetsGrid.setManaged(true);
    }

    private void hideDragTargets() {
        dragTargetsGrid.setVisible(false);
        dragTargetsGrid.setManaged(false);
    }

    /**
     * @param othersNo also mark every other still-undecided photo of the group as No
     */
    private void applyState(long photoId, PhotoRefinementState newState, boolean othersNo) {
        if (!remaining.containsKey(photoId)) {
            return;
        }
        Set<Long> others = new HashSet<>();
        if (othersNo) {
            others.addAll(remaining.keySet());
            others.remove(photoId);
        }
        // Removed at once, so a quick second key press applies to the next photo, not this one
        removeFromGroup(photoId);
        others.forEach(this::removeFromGroup);

        Flow.begin()
            .bg(() -> {
                customAlbumPhotoRepository.updateState(albumId, photoId, newState);
                if (!others.isEmpty()) {
                    customAlbumPhotoRepository.updateStateBulk(albumId, others, PhotoRefinementState.NO);
                }
                eventPublisher.publishEvent(new CustomAlbumUpdatedEvent(this, albumId));
            })
            .report("Could not save the choice");

        if (newState == PhotoRefinementState.YES) {
            // Spec §5: once any photo in the group is marked Yes, the user *may* choose
            // to advance (remaining Unassigned photos become RatherNo if they do)
            nextGroupButton.setVisible(true);
            nextGroupButton.setManaged(true);
        }
        if (remaining.isEmpty()) {
            advanceGroup();
        } else {
            resetZoom();
            renderViewer();
        }
    }

    private void removeFromGroup(long photoId) {
        remaining.remove(photoId);
        PhotoTile tile = tiles.remove(photoId);
        if (tile != null) {
            tilesPane.getChildren()
                     .remove(tile);
        }
    }

    @FXML
    public void onNextGroup() {
        Set<Long> undecided = Set.copyOf(remaining.keySet());
        Flow.begin()
            .bg(() -> {
                if (!undecided.isEmpty()) {
                    customAlbumPhotoRepository.updateStateBulk(albumId, undecided, PhotoRefinementState.RATHER_NO);
                    eventPublisher.publishEvent(new CustomAlbumUpdatedEvent(this, albumId));
                }
            })
            .fx(this::advanceGroup)
            .report("Could not save the choices");
    }

    private void advanceGroup() {
        groupIndex++;
        loadCurrentGroup();
    }

    private void finishTriage() {
        headerTitleLabel.setText("Triage complete");
        progressLabel.setText("");
        tilesPane.getChildren()
                 .clear();
        eventPublisher.publishEvent(new CustomAlbumUpdatedEvent(this, albumId));
        if (stage != null) {
            stage.close();
        }
    }

    @FXML
    public void onClose() {
        eventPublisher.publishEvent(new CustomAlbumUpdatedEvent(this, albumId));
        if (stage != null) {
            stage.close();
        }
    }
}
