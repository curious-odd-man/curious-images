package com.github.curiousoddman.curious_images.ui.controller.screen;

import com.github.curiousoddman.curious_images.dbobj.tables.records.CustomAlbumPhotoRecord;
import com.github.curiousoddman.curious_images.dbobj.tables.records.CustomAlbumRecord;
import com.github.curiousoddman.curious_images.domain.common.thumbnail.ThumbnailService;
import com.github.curiousoddman.curious_images.domain.common.thumbnail.ThumbnailUtils;
import com.github.curiousoddman.curious_images.domain.shortcuts.ShortcutRegistry;
import com.github.curiousoddman.curious_images.event.model.CustomAlbumUpdatedEvent;
import com.github.curiousoddman.curious_images.event.model.MediaRemovedEvent;
import com.github.curiousoddman.curious_images.event.model.ThumbnailsReadyEvent;
import com.github.curiousoddman.curious_images.model.GridCellData;
import com.github.curiousoddman.curious_images.model.LoadedFxml;
import com.github.curiousoddman.curious_images.model.Media;
import com.github.curiousoddman.curious_images.model.PhotoRefinementState;
import com.github.curiousoddman.curious_images.model.ShortcutAction;
import com.github.curiousoddman.curious_images.model.ViewContext;
import com.github.curiousoddman.curious_images.persistence.CustomAlbumPhotoRepository;
import com.github.curiousoddman.curious_images.persistence.CustomAlbumRepository;
import com.github.curiousoddman.curious_images.persistence.MediaRepository;
import com.github.curiousoddman.curious_images.persistence.SceneGroupRepository;
import com.github.curiousoddman.curious_images.ui.FxmlLoader;
import com.github.curiousoddman.curious_images.ui.FxmlView;
import com.github.curiousoddman.curious_images.ui.controller.custom.GridCellController;
import com.github.curiousoddman.curious_images.ui.controller.custom.GridController;
import com.github.curiousoddman.curious_images.ui.controller.services.LibraryContentListener;
import com.github.curiousoddman.curious_images.ui.controller.services.PhotoGridManager;
import com.github.curiousoddman.curious_images.ui.controller.services.ThumbnailReadyEventListener;
import com.github.curiousoddman.curious_images.ui.nodes.sections.SectionedTileView;
import com.github.curiousoddman.curious_images.ui.styles.CssClasses;
import com.github.curiousoddman.curious_images.ui.styles.ThemeManager;
import com.github.curiousoddman.curious_images.ui.util.MediaActions;
import com.github.curiousoddman.curious_images.util.async.CancellationToken;
import com.github.curiousoddman.curious_images.util.async.Flow;
import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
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
 * (Phase 6) is built entirely from scene-group  sections containing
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
    private final SceneGroupRepository       sceneGroupRepository;
    private final ShortcutRegistry           shortcutRegistry;
    private final ThumbnailService           thumbnailService;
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
    public StackPane    unrefinedPane;
    @FXML
    public Button       triageButton;

    private GridController gridController;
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
     * photoId -> the GridCellController of its tile, for the tiles on screen only.
     */
    private final Map<Long, GridCellController> unrefinedTileCells    = new HashMap<>();
    /**
     * photoId -> the wrapper node of its tile, for state-border/selection styling; on screen only.
     */
    private final Map<Long, VBox>               unrefinedTileWrappers = new HashMap<>();

    private final Map<Long, GridCellData>           dataById         = new HashMap<>();
    private final Map<Long, CustomAlbumPhotoRecord> rowById          = new HashMap<>();
    private       SectionedTileView<Long>           sectionsView;
    private       Long                              focusedPhotoId;
    /**
     * Selection used only by the "mark unselected as No" bulk action (spec §7) — cleared on every unrefined rebuild.
     */
    private final Set<Long>                         selectedPhotoIds = new HashSet<>();

    private ResourceBundle gridCellResources;

    @Override
    public void initialize(URL location, ResourceBundle resources) {
        this.gridCellResources = resources;
        LoadedFxml<GridController> loaded = fxmlLoader.load(FxmlView.PHOTO_GRID, resources);
        gridController = loaded.controller();
        refinedGridBorderPane.setCenter(loaded.parent());
        sectionsView = new SectionedTileView<>(TILE_SIZE + 24, AlbumTile::new);
        unrefinedPane.getChildren()
                     .add(sectionsView);
        // Only real scene groups have a numeric key; "Processing..." is not one
        sectionsView.enableSectionDrag(key -> key instanceof Long,
                (source, target) -> mergeGroups((Long) source, (Long) target));
    }

    private void mergeGroups(long sourceGroupId, long targetGroupId) {
        long albumId = currentAlbumId;
        Flow.begin()
            .cancelledBy(albumCancellationToken.snapshot())
            .bg(() -> {
                sceneGroupRepository.mergeGroups(albumId, sourceGroupId, targetGroupId);
                return reloadRows();
            })
            .fx(this::applyReloadedRows)
            .report("Could not merge the groups");
    }

    public void loadAlbum(long albumId) {
        currentAlbumId = albumId;
        gridController.setViewContext(new ViewContext.CustomAlbum(albumId));
        dataById.clear();
        focusedPhotoId = null;
        sectionsView.setSections(List.of());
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
            .report("Could not open the album");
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
        // Esc closes triage, so it must not merely leave full screen first
        stage.setFullScreenExitKeyCombination(KeyCombination.NO_MATCH);
        stage.setFullScreenExitHint("");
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
        dataById.keySet()
                .removeAll(event.getMediaIds());
        if (acceptedToggle.isSelected()) {
            renderRefined();
        } else {
            showSections();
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
        fxUnmanage(unrefinedPane);
    }

    private void switchToUnrefined() {
        fxManage(unrefinedPane);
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
            .onError(e -> {
                gridController.displayError("Could not load the album");
                Flow.reportFailure("Could not load the album", e);
            });
    }

    // ── Unrefined view (scene-group sections + state editing, Phase 6) ─────

    /**
     * Reads the photos of this album again, then shows the sections.
     */
    private void renderUnrefined() {
        if (currentPhotoRows.isEmpty()) {
            showSections();
            return;
        }

        List<Long> allIds = currentPhotoRows.stream()
                                            .map(CustomAlbumPhotoRecord::getPhotoId)
                                            .toList();

        Flow.begin()
            .cancelledBy(albumCancellationToken.cancelAndSnapshot())
            .bg(() -> photoGridManager.createData(mediaRepository.findMediaByIdIn(allIds)))
            .fx(data -> {
                dataById.clear();
                data.forEach(d -> dataById.put(d.mediaId(), d));
                showSections();
            })
            .report("Could not load the album");
    }

    /**
     * Re-arranges what is already loaded, after states or membership changed.
     */
    private void showSections() {
        selectedPhotoIds.clear();
        rowById.clear();
        // Group by scene_group_id; null (not yet clustered by SceneGroupingJob) gets its own
        // "Processing..." bucket rather than being hidden or crashing on a null key.
        Map<Long, List<CustomAlbumPhotoRecord>> bySceneGroup = new LinkedHashMap<>();
        List<CustomAlbumPhotoRecord>            pending      = new ArrayList<>();
        for (CustomAlbumPhotoRecord row : currentPhotoRows) {
            rowById.put(row.getPhotoId(), row);
            if (row.getSceneGroupId() == null) {
                pending.add(row);
            } else {
                bySceneGroup.computeIfAbsent(row.getSceneGroupId(), k -> new ArrayList<>())
                            .add(row);
            }
        }

        List<SectionedTileView.Section<Long>> sections      = new ArrayList<>();
        int                                   index         = 1;
        boolean                               undecidedOnly = undecidedToggle.isSelected();
        for (Map.Entry<Long, List<CustomAlbumPhotoRecord>> entry : bySceneGroup.entrySet()) {
            // Numbered before filtering, so a group keeps its number in both views
            String title = "Scene Group " + index++;
            List<CustomAlbumPhotoRecord> shown = entry.getValue()
                                                      .stream()
                                                      .filter(r -> !undecidedOnly || isUndecided(r))
                                                      .toList();
            if (!shown.isEmpty()) {
                sections.add(buildSection(entry.getKey(), title, shown));
            }
        }
        if (undecidedOnly) {
            pending.removeIf(r -> !isUndecided(r));
        }
        if (!pending.isEmpty()) {
            sections.add(buildSection("pending", "Processing...", pending));
        }
        sectionsView.setSections(sections);
    }

    private SectionedTileView.Section<Long> buildSection(Object key, String title, List<CustomAlbumPhotoRecord> rows) {
        List<Long> ids = rows.stream()
                             .map(CustomAlbumPhotoRecord::getPhotoId)
                             .filter(dataById::containsKey)
                             .toList();
        return new SectionedTileView.Section<>(key,
                title + " (" + rows.size() + " photo" + (rows.size() == 1 ? "" : "s") + ")",
                () -> buildBulkActionsRow(rows),
                ids);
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
                                        .report("Could not save the marks"));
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
                .report("Could not save the marks");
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
        } else if (rows.stream()
                       .allMatch(r -> dataById.containsKey(r.getPhotoId()))) {
            showSections();
        } else {
            renderUnrefined();
        }
    }

    /**
     * One reusable tile of the All / Undecided views.
     */
    private class AlbumTile implements SectionedTileView.Tile<Long> {
        private final GridCellController                      cell;
        private final VBox                                    box;
        private final Map<PhotoRefinementState, ToggleButton> buttons = new LinkedHashMap<>();
        private       long                                    photoId;

        private AlbumTile() {
            LoadedFxml<GridCellController> loaded = fxmlLoader.load(FxmlView.PHOTO_CELL, gridCellResources);
            cell = loaded.controller();
            cell.bindThumbnailSize(new javafx.beans.property.SimpleDoubleProperty(TILE_SIZE));
            cell.setSelectedMediaIdsSupplier(() -> selectedPhotoIds);
            cell.setViewContextSupplier(gridController::getViewContext);
            Parent cellNode = loaded.parent();
            cellNode.setStyle("-fx-pref-width: " + TILE_SIZE + "; -fx-pref-height: " + TILE_SIZE + ";");

            ToggleGroup stateGroup   = new ToggleGroup();
            HBox        stateButtons = new HBox(2);
            for (PhotoRefinementState state : ALL_STATES) {
                ToggleButton tb      = new ToggleButton(state.getShortLabel());
                Tooltip      tooltip = new Tooltip();
                tooltip.setOnShowing(e -> tooltip.setText(state.getDisplayLabel() + shortcutHint(state)));
                tooltip.setText(state.getDisplayLabel());
                Tooltip.install(tb, tooltip);
                tb.setToggleGroup(stateGroup);
                tb.setOnAction(e -> onTileStateChanged(photoId, state));
                buttons.put(state, tb);
                stateButtons.getChildren()
                            .add(tb);
            }

            box = new VBox(4, cellNode, stateButtons);
            box.getStyleClass()
               .add(CssClasses.PHOTO_TILE);
            box.setFocusTraversable(true);
            box.focusedProperty()
               .addListener((obs, was, focused) -> {
                   if (focused) {
                       focusedPhotoId = photoId;
                   }
               });
            box.setOnMouseClicked(e -> {
                box.requestFocus(); // without focus the number shortcuts never reach the tile
                focusedPhotoId = photoId;
                if (e.getButton() == MouseButton.PRIMARY) { // right-click opens the menu, keeping the selection
                    toggleTileSelection(photoId);
                }
            });
            box.setOnKeyPressed(e -> {
                if (e.getCode() == KeyCode.DELETE) {
                    Set<Long> targets = selectedPhotoIds.isEmpty() ? Set.of(photoId) : selectedPhotoIds;
                    mediaActions.delete(box, targets, gridController.getViewContext(), null);
                    e.consume();
                    return;
                }
                PhotoRefinementState mapped = stateForShortcutEvent(e);
                if (mapped != null) {
                    onTileStateChanged(photoId, mapped);
                }
            });
        }

        @Override
        public javafx.scene.Node node() {
            return box;
        }

        @Override
        public void show(Long id) {
            photoId = id;
            // A focused tile that now shows another photo must not take that photo's shortcuts
            if (box.isFocused() && !id.equals(focusedPhotoId)) {
                sectionsView.requestFocus();
            }
            GridCellData data = dataById.get(id);
            if (data.thumbnail()
                    .isPending()) {
                if (thumbnailService.isFailed(id)) {
                    data.thumbnail()
                        .setUnavailable();
                } else {
                    thumbnailService.prioritize(List.of(id));
                }
            }
            cell.showPlaceholder(data);
            cell.showImage(data);

            PhotoRefinementState state = PhotoRefinementState.fromDbValue(rowById.get(id)
                                                                                 .getState());
            buttons.forEach((value, button) -> button.setSelected(value == state));
            unrefinedTileCells.put(id, cell);
            unrefinedTileWrappers.put(id, box);
            applyBorderClass(id, state);
            box.getStyleClass()
               .remove(CssClasses.PHOTO_TILE_SELECTED);
            if (selectedPhotoIds.contains(id)) {
                box.getStyleClass()
                   .add(CssClasses.PHOTO_TILE_SELECTED);
            }
        }

        @Override
        public void hide(Long id) {
            if (unrefinedTileCells.remove(id, cell)) {
                unrefinedTileWrappers.remove(id);
                thumbnailService.deprioritize(List.of(id));
            }
        }
    }

    /**
     * " (5)" for the key that gives a photo this state, as currently bound.
     */
    private String shortcutHint(PhotoRefinementState state) {
        return REFINE_SHORTCUT_STATES.entrySet()
                                     .stream()
                                     .filter(entry -> entry.getValue() == state)
                                     .map(entry -> " (" + shortcutRegistry.resolve(entry.getKey())
                                                                          .getDisplayText() + ")")
                                     .findFirst()
                                     .orElse("");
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
                    showSections();
                }
            })
            .report("Could not save the mark");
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
        thumbnailUtils.updateThumbnailImage(unrefinedTileCells, dataById::get, event);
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
            .report("Could not reload the album");
    }
}
