package com.github.curiousoddman.curious_images.ui.controller.screen;

import javafx.scene.input.MouseButton;
import javafx.scene.input.KeyCode;
import com.github.curiousoddman.curious_images.ui.controller.services.LibraryContentListener;
import com.github.curiousoddman.curious_images.event.model.MediaRemovedEvent;
import com.github.curiousoddman.curious_images.model.ViewContext;
import com.github.curiousoddman.curious_images.ui.util.MediaActions;
import com.github.curiousoddman.curious_images.dbobj.tables.records.CustomAlbumPhotoRecord;
import com.github.curiousoddman.curious_images.dbobj.tables.records.CustomAlbumRecord;
import com.github.curiousoddman.curious_images.domain.shortcuts.ShortcutRegistry;
import com.github.curiousoddman.curious_images.event.model.CustomAlbumUpdatedEvent;
import com.github.curiousoddman.curious_images.event.model.ThumbnailsReadyEvent;
import com.github.curiousoddman.curious_images.model.GridCellData;
import com.github.curiousoddman.curious_images.model.LoadedFxml;
import com.github.curiousoddman.curious_images.model.Media;
import com.github.curiousoddman.curious_images.model.PhotoRefinementState;
import com.github.curiousoddman.curious_images.model.ShortcutAction;
import com.github.curiousoddman.curious_images.persistence.CustomAlbumPhotoRepository;
import com.github.curiousoddman.curious_images.persistence.CustomAlbumRepository;
import com.github.curiousoddman.curious_images.persistence.MediaRepository;
import com.github.curiousoddman.curious_images.ui.FxmlLoader;
import com.github.curiousoddman.curious_images.ui.FxmlView;
import com.github.curiousoddman.curious_images.ui.controller.custom.GridCellController;
import com.github.curiousoddman.curious_images.ui.controller.custom.GridController;
import com.github.curiousoddman.curious_images.ui.controller.services.PhotoGridManager;
import com.github.curiousoddman.curious_images.ui.controller.services.ThumbnailReadyEventListener;
import com.github.curiousoddman.curious_images.ui.styles.CssClasses;
import com.github.curiousoddman.curious_images.ui.styles.ThemeManager;
import com.github.curiousoddman.curious_images.util.async.CancellationToken;
import com.github.curiousoddman.curious_images.util.async.Flow;
import com.github.curiousoddman.curious_images.domain.common.thumbnail.ThumbnailUtils;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TitledPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.net.URL;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.stream.Collectors;

import static com.github.curiousoddman.curious_images.ui.util.UiUtils.fxManage;
import static com.github.curiousoddman.curious_images.ui.util.UiUtils.fxUnmanage;

/**
 * Controller for {@code custom_album.fxml} — the Refined/Unrefined shell for one custom album
 * (album-refinement-feature-spec.md §7).
 * <p>
 * Refined view reuses a single embedded {@link GridController} (Phase 5). Unrefined view
 * (Phase 6) is built entirely from scene-group {@link TitledPane} sections containing
 * {@code photo_cell.fxml} tiles ({@link GridCellController} is {@code @Scope("prototype")}, so
 * many instances are safe — see the FXML header comment for why this deliberately does NOT use
 * more {@link GridController} instances instead).
 * <p>
 * Keyboard shortcuts (digits 1–5 while a tile has focus) and the exact bulk-action button set are
 * a reasonable first pass — the implementation plan flags exact key bindings as still open.
 */
@Slf4j
@Component
@Lazy
@RequiredArgsConstructor
public class CustomAlbumController implements Initializable, ThumbnailReadyEventListener, LibraryContentListener {

    private static final PhotoRefinementState[] ALL_STATES = PhotoRefinementState.values();
    private static final double                 TILE_SIZE  = 140.0;

    private final FxmlLoader                 fxmlLoader;
    private final PhotoGridManager           photoGridManager;
    private final MediaRepository            mediaRepository;
    private final CustomAlbumRepository      customAlbumRepository;
    private final CustomAlbumPhotoRepository customAlbumPhotoRepository;
    private final ShortcutRegistry           shortcutRegistry;
    private final ThumbnailUtils             thumbnailUtils;
    private final MediaActions               mediaActions;

    @FXML
    public Label        albumNameLabel;
    @FXML
    public Label        lockedHintLabel;
    @FXML
    public ToggleButton allToggle;
    @FXML
    public ToggleButton undecidedToggle;
    @FXML
    public ToggleButton acceptedToggle;
    @FXML
    public BorderPane   refinedGridBorderPane;
    @FXML
    public ScrollPane   unrefinedScrollPane;
    @FXML
    public VBox         unrefinedSectionsBox;
    @FXML
    public Button       triageButton;

    private GridController gridController;
    private double         pendingScroll;
    private long           currentAlbumId;
    private boolean        refinedLocked = true;

    /**
     * Guards async work scoped to "which album is currently open" (loading the album's rows,
     * refreshing them, rendering the Unrefined sections) — distinct from
     * {@link GridController#beginLoad()}, which only guards the Refined grid's own contents.
     */
    private final CancellationToken albumCancellationToken = new CancellationToken();

    /**
     * All membership rows for the current album; mutated in place as states change so toggling/refreshing doesn't need a DB round-trip.
     */
    private List<CustomAlbumPhotoRecord> currentPhotoRows = new ArrayList<>();

    /**
     * photoId -> its currently-rendered tile's GridCellController, for thumbnail-ready refresh.
     */
    private final Map<Long, GridCellController> unrefinedTileCells    = new HashMap<>();
    /**
     * photoId -> its currently-rendered tile's wrapper node, for state-border/selection styling.
     */
    private final Map<Long, VBox>               unrefinedTileWrappers = new HashMap<>();
    /**
     * Selection used only by the "mark unselected as No" bulk action (spec §7) — cleared on every unrefined rebuild.
     */
    private final Set<Long>                     selectedPhotoIds      = new HashSet<>();

    private ResourceBundle gridCellResources;

    @Override
    public void initialize(URL location, ResourceBundle resources) {
        this.gridCellResources = resources;
        LoadedFxml<GridController> loaded = fxmlLoader.load(FxmlView.PHOTO_GRID, resources);
        gridController = loaded.controller();
        refinedGridBorderPane.setCenter(loaded.parent());
    }

    public void loadAlbum(long albumId) {
        currentAlbumId = albumId;
        gridController.setViewContext(new ViewContext.CustomAlbum(albumId));
        pendingScroll = 0;
        unrefinedSectionsBox.getChildren()
                            .clear();
        triageButton.setDisable(true);
        Flow.begin()
            .cancelledBy(albumCancellationToken.cancelAndSnapshot())
            .bg(() -> {
                Optional<CustomAlbumRecord>  albumOpt = customAlbumRepository.findById(albumId);
                List<CustomAlbumPhotoRecord> rows     = customAlbumPhotoRepository.findByAlbumId(albumId);
                return new LoadedAlbum(albumOpt.orElse(null), rows);
            })
            .fx(loaded -> {
                if (loaded.album() != null) {
                    albumNameLabel.setText(loaded.album()
                                                 .getName());
                }
                currentPhotoRows = loaded.rows();
                applyLockState();
                allToggle.setSelected(true);
                switchToUnrefined();
                renderUnrefined();
            })
            .run();
    }

    private record LoadedAlbum(CustomAlbumRecord album, List<CustomAlbumPhotoRecord> rows) {}

    private void applyLockState() {
        refinedLocked = currentPhotoRows.stream()
                                        .noneMatch(r -> r.getState() == PhotoRefinementState.YES.getDbValue());
        acceptedToggle.setDisable(refinedLocked);
        fxManage(refinedLocked, lockedHintLabel);
        updateCounts();
        if (refinedLocked && acceptedToggle.isSelected()) {
            // The last remaining Yes photo just got changed away while Refined was showing —
            // re-lock immediately per spec §7, rather than leaving a stale Refined view up.
            allToggle.setSelected(true);
            switchToUnrefined();
            renderUnrefined();
        }
    }

    private void updateCounts() {
        long accepted = currentPhotoRows.stream()
                                        .filter(r -> r.getState() == PhotoRefinementState.YES.getDbValue())
                                        .count();
        long undecided = currentPhotoRows.stream()
                                         .filter(CustomAlbumController::isUndecided)
                                         .count();
        allToggle.setText("All (" + currentPhotoRows.size() + ")");
        undecidedToggle.setText("Undecided (" + undecided + ")");
        acceptedToggle.setText("Accepted (" + accepted + ")");
        // Triage only walks Unassigned photos that already belong to a scene group
        triageButton.setDisable(currentPhotoRows.stream()
                                                .noneMatch(r -> r.getState() == PhotoRefinementState.UNASSIGNED.getDbValue()
                                                        && r.getSceneGroupId() != null));
    }

    private static boolean isUndecided(CustomAlbumPhotoRecord row) {
        return row.getState() != PhotoRefinementState.YES.getDbValue()
                && row.getState() != PhotoRefinementState.NO.getDbValue();
    }

    @FXML
    public void onShowAccepted() {
        acceptedToggle.setSelected(true); // clicking the active toggle must not deselect it
        if (refinedLocked) {
            allToggle.setSelected(true);
            return;
        }
        switchToRefined();
        renderRefined();
    }

    @FXML
    public void onShowAll() {
        allToggle.setSelected(true);
        switchToUnrefined();
        renderUnrefined();
    }

    @FXML
    public void onShowUndecided() {
        undecidedToggle.setSelected(true);
        switchToUnrefined();
        renderUnrefined();
    }

    @FXML
    public void onOpenTriage() {
        LoadedFxml<TriageController> loaded     = fxmlLoader.load(FxmlView.TRIAGE, null);
        TriageController             controller = loaded.controller();

        Stage stage = new Stage();
        stage.setFullScreen(true);
        stage.setTitle("Triage — " + albumNameLabel.getText());
        stage.initModality(Modality.APPLICATION_MODAL);
        stage.initOwner(triageButton.getScene()
                                    .getWindow());
        Scene scene = new Scene(loaded.parent());
        ThemeManager.register(scene);
        stage.setScene(scene);
        controller.setStage(stage);
        controller.init(currentAlbumId);
        stage.showAndWait();
        ThemeManager.unregister(scene);

        // Triage may have changed states/Yes-count while this album's panel sat behind the modal
        // — refresh rather than assume nothing changed.
        refreshRowsAndRerenderAsync();
    }

    @Override
    public void onMediaRemoved(MediaRemovedEvent event) {
        if (event.getFrom() != null && !event.getFrom()
                                             .equals(gridController.getViewContext())) {
            return;
        }
        if (!currentPhotoRows.removeIf(row -> event.getMediaIds()
                                                   .contains(row.getPhotoId()))) {
            return;
        }
        applyLockState();
        if (acceptedToggle.isSelected()) {
            renderRefined();
        } else {
            renderUnrefined();
        }
    }

    @Override
    public void onMissingStateChanged() {
        gridController.onMissingStateChanged();
        unrefinedTileCells.values()
                          .forEach(GridCellController::refreshMissing);
    }

    private void switchToRefined() {
        fxManage(refinedGridBorderPane);
        fxUnmanage(unrefinedScrollPane);
    }

    private void switchToUnrefined() {
        fxManage(unrefinedScrollPane);
        fxUnmanage(refinedGridBorderPane);
    }

    // ── Refined view ────────────────────────────────────────────────────────

    private void renderRefined() {
        List<Long> photoIds = currentPhotoRows.stream()
                                              .filter(r -> r.getState() == PhotoRefinementState.YES.getDbValue())
                                              .map(CustomAlbumPhotoRecord::getPhotoId)
                                              .toList();
        if (photoIds.isEmpty()) {
            gridController.populatePhotoGrid(List.of());
            return;
        }
        Flow.begin()
            .cancelledBy(gridController.beginLoad())
            .bg(() -> sortedByCaptureDate(mediaRepository.findMediaByIdIn(photoIds)))
            .bg(photoGridManager::createData)
            .fx(gridController::populatePhotoGrid)
            .run();
    }

    // ── Unrefined view (scene-group sections + state editing, Phase 6) ─────

    private void renderUnrefined() {
        if (!unrefinedSectionsBox.getChildren()
                                 .isEmpty()) {
            pendingScroll = unrefinedScrollPane.getVvalue();
        }
        unrefinedSectionsBox.getChildren()
                            .clear();
        unrefinedTileCells.clear();
        unrefinedTileWrappers.clear();
        selectedPhotoIds.clear();

        if (currentPhotoRows.isEmpty()) {
            return;
        }

        List<Long> allIds = currentPhotoRows.stream()
                                            .map(CustomAlbumPhotoRecord::getPhotoId)
                                            .toList();

        Flow.begin()
            .cancelledBy(albumCancellationToken.cancelAndSnapshot())
            .bg(() -> photoGridManager.createData(mediaRepository.findMediaByIdIn(allIds))
                                      .stream()
                                      .collect(Collectors.toMap(GridCellData::mediaId, d -> d)))
            .fx(this::buildSections)
            .run();
    }

    private void buildSections(Map<Long, GridCellData> dataById) {
        // Group by scene_group_id; null (not yet clustered by SceneGroupingJob) gets its own
        // "Processing..." bucket rather than being hidden or crashing on a null key.
        Map<Long, List<CustomAlbumPhotoRecord>> bySceneGroup = new LinkedHashMap<>();
        List<CustomAlbumPhotoRecord>            pending      = new ArrayList<>();
        for (CustomAlbumPhotoRecord row : currentPhotoRows) {
            if (row.getSceneGroupId() == null) {
                pending.add(row);
            } else {
                bySceneGroup.computeIfAbsent(row.getSceneGroupId(), k -> new ArrayList<>())
                            .add(row);
            }
        }

        List<TitledPane> sections = new ArrayList<>();
        int              index    = 1;
        boolean          undecidedOnly = undecidedToggle.isSelected();
        for (Map.Entry<Long, List<CustomAlbumPhotoRecord>> entry : bySceneGroup.entrySet()) {
            // Numbered before filtering, so a group keeps its number in both views
            String                       title = "Scene Group " + index++;
            List<CustomAlbumPhotoRecord> shown = entry.getValue()
                                                      .stream()
                                                      .filter(r -> !undecidedOnly || isUndecided(r))
                                                      .toList();
            if (!shown.isEmpty()) {
                sections.add(buildSection(title, shown, dataById));
            }
        }
        if (undecidedOnly) {
            pending.removeIf(r -> !isUndecided(r));
        }
        if (!pending.isEmpty()) {
            sections.add(buildSection("Processing...", pending, dataById));
        }
        unrefinedSectionsBox.getChildren()
                            .setAll(sections);
        double scroll = pendingScroll;
        Platform.runLater(() -> unrefinedScrollPane.setVvalue(scroll));
    }

    private TitledPane buildSection(String title, List<CustomAlbumPhotoRecord> rows, Map<Long, GridCellData> dataById) {
        HBox bulkActionsRow = buildBulkActionsRow(rows);

        FlowPane tilesPane = new FlowPane(8, 8);
        for (CustomAlbumPhotoRecord row : rows) {
            GridCellData data = dataById.get(row.getPhotoId());
            if (data != null) {
                tilesPane.getChildren()
                         .add(buildTile(row, data));
            }
        }

        VBox       content = new VBox(8, bulkActionsRow, tilesPane);
        TitledPane pane    = new TitledPane(title + " (" + rows.size() + " photo" + (rows.size() == 1 ? "" : "s") + ")", content);
        pane.setExpanded(true);
        return pane;
    }

    private HBox buildBulkActionsRow(List<CustomAlbumPhotoRecord> rows) {
        Set<Long> groupPhotoIds = rows.stream()
                                      .map(CustomAlbumPhotoRecord::getPhotoId)
                                      .collect(Collectors.toSet());

        HBox  row      = new HBox(6);
        Label setLabel = new Label("Set group:");
        row.getChildren()
           .add(setLabel);
        for (PhotoRefinementState state : ALL_STATES) {
            Button button = new Button(state.getDisplayLabel());
            button.getStyleClass()
                  .add(CssClasses.STATE_BADGE_PREFIX + state.getCssSuffix());
            button.setOnAction(e -> Flow.begin()
                                        .cancelledBy(albumCancellationToken.snapshot())
                                        .bg(() -> {
                                            customAlbumPhotoRepository.updateStateBulk(currentAlbumId, groupPhotoIds, state);
                                            return reloadRows();
                                        })
                                        .fx(this::applyReloadedRows)
                                        .run());
            row.getChildren()
               .add(button);
        }

        Button exceptSelectedButton = getButton(groupPhotoIds);
        row.getChildren()
           .add(exceptSelectedButton);

        return row;
    }

    private Button getButton(Set<Long> groupPhotoIds) {
        Button exceptSelectedButton = new Button("Mark unselected as No");
        exceptSelectedButton.setOnAction(e -> {
            // Only the photos shown in this section: the Undecided view hides some of the group
            Set<Long> others = new HashSet<>(groupPhotoIds);
            others.removeAll(selectedPhotoIds);
            Flow.begin()
                .cancelledBy(albumCancellationToken.snapshot())
                .bg(() -> {
                    customAlbumPhotoRepository.updateStateBulk(currentAlbumId, others, PhotoRefinementState.NO);
                    return reloadRows();
                })
                .fx(this::applyReloadedRows)
                .run();
        });
        return exceptSelectedButton;
    }

    private List<CustomAlbumPhotoRecord> reloadRows() {
        return new ArrayList<>(customAlbumPhotoRepository.findByAlbumId(currentAlbumId));
    }

    private void applyReloadedRows(List<CustomAlbumPhotoRecord> rows) {
        currentPhotoRows = rows;
        applyLockState();
        if (acceptedToggle.isSelected()) {
            renderRefined();
        } else {
            renderUnrefined();
        }
    }

    private VBox buildTile(CustomAlbumPhotoRecord row, GridCellData data) {
        long photoId = row.getPhotoId();

        LoadedFxml<GridCellController> loaded         = fxmlLoader.load(FxmlView.PHOTO_CELL, gridCellResources);
        GridCellController             cellController = loaded.controller();
        cellController.bindThumbnailSize(new javafx.beans.property.SimpleDoubleProperty(TILE_SIZE));
        cellController.setSelectedMediaIdsSupplier(() -> selectedPhotoIds);
        cellController.setViewContextSupplier(gridController::getViewContext);
        cellController.showPlaceholder(data);
        cellController.showImage(data);
        Parent cellNode = loaded.parent();
        cellNode.setStyle("-fx-pref-width: " + TILE_SIZE + "; -fx-pref-height: " + TILE_SIZE + ";");

        ToggleGroup          stateGroup   = new ToggleGroup();
        HBox                 stateButtons = new HBox(2);
        PhotoRefinementState currentState = PhotoRefinementState.fromDbValue(row.getState());
        for (PhotoRefinementState state : ALL_STATES) {
            ToggleButton tb = new ToggleButton(state.getShortLabel());
            Tooltip.install(tb, new Tooltip(state.getDisplayLabel()));
            tb.setToggleGroup(stateGroup);
            tb.setSelected(state == currentState);
            tb.setOnAction(e -> onTileStateChanged(photoId, state));
            stateButtons.getChildren()
                        .add(tb);
        }

        VBox tile = new VBox(4, cellNode, stateButtons);
        tile.getStyleClass()
            .addAll(CssClasses.PHOTO_TILE, CssClasses.STATE_BORDER_PREFIX + currentState.getCssSuffix());
        tile.setFocusTraversable(true);
        tile.setOnMouseClicked(e -> {
            tile.requestFocus(); // without focus the number shortcuts never reach the tile
            if (e.getButton() == MouseButton.PRIMARY) { // right-click opens the menu, keeping the selection
                toggleTileSelection(photoId);
            }
        });
        tile.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.DELETE) {
                Set<Long> targets = selectedPhotoIds.isEmpty() ? Set.of(photoId) : selectedPhotoIds;
                mediaActions.delete(tile, targets, gridController.getViewContext(), null);
                e.consume();
                return;
            }
            PhotoRefinementState mapped = stateForShortcutEvent(e);
            if (mapped != null) {
                onTileStateChanged(photoId, mapped);
            }
        });

        unrefinedTileCells.put(photoId, cellController);
        unrefinedTileWrappers.put(photoId, tile);
        return tile;
    }

    private static final Map<ShortcutAction, PhotoRefinementState> REFINE_SHORTCUT_STATES = Map.of(
            ShortcutAction.REFINE_MARK_NO, PhotoRefinementState.NO,
            ShortcutAction.REFINE_MARK_RATHER_NO, PhotoRefinementState.RATHER_NO,
            ShortcutAction.REFINE_MARK_UNASSIGNED, PhotoRefinementState.UNASSIGNED,
            ShortcutAction.REFINE_MARK_RATHER_YES, PhotoRefinementState.RATHER_YES,
            ShortcutAction.REFINE_MARK_YES, PhotoRefinementState.YES);

    /**
     * Matches the pressed key against every REFINE_* action's current (possibly user-rebound) binding.
     */
    private PhotoRefinementState stateForShortcutEvent(javafx.scene.input.KeyEvent event) {
        for (var entry : REFINE_SHORTCUT_STATES.entrySet()) {
            if (shortcutRegistry.resolve(entry.getKey())
                                .match(event)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private void toggleTileSelection(long photoId) {
        VBox tile = unrefinedTileWrappers.get(photoId);
        if (tile == null) {
            return;
        }
        if (!selectedPhotoIds.remove(photoId)) {
            selectedPhotoIds.add(photoId);
        }
        boolean selected = selectedPhotoIds.contains(photoId);
        if (selected) {
            tile.getStyleClass()
                .add(CssClasses.PHOTO_TILE_SELECTED);
        } else {
            tile.getStyleClass()
                .remove(CssClasses.PHOTO_TILE_SELECTED);
        }
    }

    private void onTileStateChanged(long photoId, PhotoRefinementState newState) {
        Flow.begin()
            .bg(() -> customAlbumPhotoRepository.updateState(currentAlbumId, photoId, newState))
            .fx(() -> {
                currentPhotoRows.stream()
                                .filter(r -> r.getPhotoId() == photoId)
                                .findFirst()
                                .ifPresent(r -> r.setState(newState.getDbValue()));
                applyBorderClass(photoId, newState);
                applyLockState();
                if (undecidedToggle.isSelected()
                        && (newState == PhotoRefinementState.YES || newState == PhotoRefinementState.NO)) {
                    renderUnrefined();
                }
            })
            .run();
    }

    private void applyBorderClass(long photoId, PhotoRefinementState newState) {
        VBox tile = unrefinedTileWrappers.get(photoId);
        if (tile == null) {
            return;
        }
        tile.getStyleClass()
            .removeIf(c -> c.startsWith(CssClasses.STATE_BORDER_PREFIX) && !c.startsWith(CssClasses.STATE_BADGE_PREFIX));
        tile.getStyleClass()
            .add(CssClasses.STATE_BORDER_PREFIX + newState.getCssSuffix());
    }

    private static List<Media> sortedByCaptureDate(List<Media> photos) {
        return photos.stream()
                     .sorted(Comparator.comparing(Media::getCaptureDate, Comparator.nullsLast(Comparator.naturalOrder())))
                     .toList();
    }

    @Override
    public void onThumbnailReady(ThumbnailsReadyEvent event) {
        if (gridController != null) {
            gridController.onThumbnailReady(event);
        }
        // Update the tiles in place: rebuilding the view would lose the selection and focus
        thumbnailUtils.updateThumbnailImage(unrefinedTileCells, id -> {
            GridCellController cell = unrefinedTileCells.get(id);
            return cell == null ? null : cell.getGridCellData();
        }, event);
    }

    /**
     * Refreshes if this event is for whichever album is currently open — e.g. the scene-grouping
     * sweep just finished processing it. A no-op for every other album.
     */
    @EventListener
    public void onCustomAlbumUpdated(CustomAlbumUpdatedEvent event) {
        if (event.getCustomAlbumId() != currentAlbumId) {
            return;
        }
        refreshRowsAndRerenderAsync();
    }

    private void refreshRowsAndRerenderAsync() {
        Flow.begin()
            .cancelledBy(albumCancellationToken.snapshot())
            .bg(this::reloadRows)
            .fx(this::applyReloadedRows)
            .run();
    }
}
