package com.github.curiousoddman.curious_images.ui.controller.custom;

import lombok.Getter;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.control.skin.VirtualFlow;
import com.github.curiousoddman.curious_images.ui.controller.services.LibraryContentListener;
import com.github.curiousoddman.curious_images.event.model.MediaRemovedEvent;
import com.github.curiousoddman.curious_images.model.ViewContext;
import com.github.curiousoddman.curious_images.ui.util.AlertHelper;
import com.github.curiousoddman.curious_images.ui.util.MediaActions;
import com.github.curiousoddman.curious_images.domain.library.MissingMediaService;
import com.github.curiousoddman.curious_images.domain.common.thumbnail.ThumbnailService;
import com.github.curiousoddman.curious_images.domain.common.thumbnail.ThumbnailUtils;
import com.github.curiousoddman.curious_images.event.model.ThumbnailsReadyEvent;
import com.github.curiousoddman.curious_images.model.GridCellData;
import com.github.curiousoddman.curious_images.model.Media;
import com.github.curiousoddman.curious_images.model.bundle.GridCellResources;
import com.github.curiousoddman.curious_images.ui.FxmlLoader;
import com.github.curiousoddman.curious_images.ui.controller.services.PhotoGridModel;
import com.github.curiousoddman.curious_images.ui.controller.services.ThumbnailReadyEventListener;
import com.github.curiousoddman.curious_images.ui.nodes.photogrid.PhotoGridCallbacks;
import com.github.curiousoddman.curious_images.ui.nodes.photogrid.PhotoGridRow;
import com.github.curiousoddman.curious_images.ui.nodes.photogrid.PhotoRowCell;
import com.github.curiousoddman.curious_images.ui.nodes.photogrid.RubberBandSelection;
import com.github.curiousoddman.curious_images.ui.util.UiUtils;
import com.github.curiousoddman.curious_images.util.async.CancellationToken;
import com.github.curiousoddman.curious_images.util.async.DelayedAction;
import com.github.curiousoddman.curious_images.util.async.Flow;
import javafx.beans.value.ObservableValue;
import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.Slider;
import javafx.scene.Node;
import javafx.scene.shape.Rectangle;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.awt.*;
import java.io.File;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
@Scope("prototype")
@RequiredArgsConstructor
public class GridController implements Initializable, PhotoGridCallbacks, ThumbnailReadyEventListener, LibraryContentListener {
    public static final int MAX_THUMBNAIL_DECODE_SIZE = 320;

    private static final double CELL_HPADDING         = 12.0; // photo_cell.fxml left+right padding
    private static final double ROW_HGAP              = 8.0;  // photo_grid_row.fxml HBox spacing
    private static final double GRID_HPADDING         = 20.0; // ListView left+right padding
    private static final double SCROLLBAR_ALLOWANCE   = 16.0; // room for the ListView's own scrollbar
    private static final double LABEL_HEIGHT_ESTIMATE = 40.0; // wrapped filename label, ~2 lines
    private static final double ROW_VGAP              = 8.0;  // vertical gap between grid rows

    private static final int GRID_METRICS_DEBOUNCE_MS = 150;

    private final FxmlLoader     fxmlLoader;
    private final ThumbnailUtils thumbnailUtils;
    private final ThumbnailService thumbnailService;
    private final MediaActions   mediaActions;
    private final MissingMediaService missingMediaService;

    /**
     * The album or person whose photos this grid shows, {@code null} otherwise.
     */
    @Getter
    private ViewContext viewContext;

    @FXML
    public ListView<PhotoGridRow> listView;
    @FXML
    public Slider                 thumbnailSizeSlider;
    @FXML
    public Label                  photoCountLabel;
    @FXML
    public Rectangle              selectionFrame;

    private int lastColumns = -1;

    private final PhotoGridModel                photoGridModel      = new PhotoGridModel();
    private final Map<Long, GridCellController> visiblePhotoCells   = new HashMap<>();
    private final DelayedAction                 gridMetricsDebounce = new DelayedAction(GRID_METRICS_DEBOUNCE_MS, TimeUnit.MILLISECONDS);

    private final Set<Long> selectedMediaIds = new LinkedHashSet<>();
    private       Long      selectionAnchorId;

    @Override
    public void initialize(URL location, ResourceBundle resources) {
        listView.setCellFactory(lv -> new PhotoRowCell(this, fxmlLoader, (GridCellResources) resources));
        listView.setFocusTraversable(false);
        new RubberBandSelection(listView, selectionFrame, this::visibleTiles,
                () -> selectedMediaIds, this::replaceSelection);
        listView.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> listView.requestFocus());
        listView.addEventHandler(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.DELETE && !selectedMediaIds.isEmpty()) {
                mediaActions.delete(listView, selectedMediaIds, viewContext, null);
                e.consume();
            }
        });

        listView.widthProperty()
                .addListener((obs, oldValue, newValue) ->
                        gridMetricsDebounce.reSchedule(() -> recomputeGridMetrics(false)));
        thumbnailSizeSlider.valueProperty()
                           .addListener((obs, oldValue, newValue) ->
                                   gridMetricsDebounce.reSchedule(() -> recomputeGridMetrics(false)));
    }

    public void setViewContext(ViewContext viewContext) {
        this.viewContext = viewContext;
    }

    @Override
    public void onMediaRemoved(MediaRemovedEvent event) {
        if (event.getFrom() != null && !event.getFrom()
                                             .equals(viewContext)) {
            return;
        }
        List<GridCellData> kept = photoGridModel.cells()
                                                .stream()
                                                .filter(cell -> !event.getMediaIds()
                                                                      .contains(cell.mediaId()))
                                                .toList();
        if (kept.size() == photoGridModel.size()) {
            return;
        }
        VirtualFlow<?> flow  = (VirtualFlow<?>) listView.lookup(".virtual-flow");
        int            first = flow == null || flow.getFirstVisibleCell() == null
                ? 0
                : flow.getFirstVisibleCell()
                      .getIndex();
        populatePhotoGrid(kept);
        listView.scrollTo(first);
    }

    @Override
    public void onMissingStateChanged() {
        visiblePhotoCells.values()
                         .forEach(GridCellController::refreshMissing);
    }

    public void clear() {
        visiblePhotoCells.clear();
        photoGridModel.clear();
        photoCountLabel.setText("");
        clearSelection();
    }

    /**
     * Marks the start of a new grid load, invalidating any earlier load (or row-show) still in
     * flight. Callers should pass the returned snapshot to {@link Flow#cancelledBy}.
     */
    public CancellationToken.Snapshot beginLoad() {
        return photoGridModel.invalidate();
    }

    public void populatePhotoGrid(List<GridCellData> photos) {
        photoGridModel.invalidate();
        visiblePhotoCells.clear();
        photoGridModel.setCells(photos);
        photoCountLabel.setText(photos.size() + " media" + (photos.size() == 1 ? "" : "s"));
        recomputeGridMetrics(true); // force a regroup even if the column count is unchanged
        clearSelection();
    }

    private void recomputeGridMetrics(boolean force) {
        double viewportWidth = listView.getWidth();
        if (viewportWidth <= 0) {
            return; // not laid out yet; the width listener will fire again once it is
        }
        double thumbSize = thumbnailSizeSlider.getValue();
        double cellWidth = thumbSize + CELL_HPADDING + ROW_HGAP;
        int    columns   = Math.max(1, (int) Math.floor((viewportWidth - GRID_HPADDING - SCROLLBAR_ALLOWANCE) / cellWidth));
        double rowHeight = thumbSize + LABEL_HEIGHT_ESTIMATE + ROW_VGAP;

        listView.setFixedCellSize(rowHeight);

        if (force || columns != lastColumns) {
            lastColumns = columns;
            regroupIntoRows(columns);
        }
    }

    private void regroupIntoRows(int columns) {
        List<PhotoGridRow> rows = new ArrayList<>();
        for (int i = 0; i < photoGridModel.size(); i += columns) {
            rows.add(new PhotoGridRow(photoGridModel.photosSlice(i, i + columns)));
        }
        listView.getItems()
                .setAll(rows);
    }

    @Override
    public ObservableValue<Number> thumbnailSizeProperty() {
        return thumbnailSizeSlider.valueProperty();
    }

    @Override
    public void onPhotoClicked(Media photo) {
        if (photo.isVideo()) {
            openInOsPlayer(photo);
            return;
        }
        Integer idx = photoGridModel.indexById(photo.getId());
        if (idx != null) {
            openSlideshow(photoGridModel.media(), idx);
        }
    }

    /**
     * Full-screen playback for videos hands off to the OS's default video player rather than the
     * in-app slideshow viewer (implementation plan §4) — no proxy-transcode step is needed here
     * either, since accepted formats are restricted at import time to what a typical OS player
     * handles natively (and then some).
     */
    private void openInOsPlayer(Media video) {
        String absolutePath = video.getAbsolutePath();
        if (absolutePath == null) {
            log.warn("Cannot open video {} — no absolute path on record", video.getId());
            return;
        }
        File file = new File(absolutePath);
        boolean present = file.isFile();
        Flow.begin()
            .bg(() -> missingMediaService.report(Map.of(video.getId(), present)))
            .run();
        if (!present) {
            log.warn("Cannot open video {} — file missing on disk: {}", video.getId(), absolutePath);
            AlertHelper.showWarning(listView, "File not found",
                    "This file is no longer on disk:\n" + absolutePath);
            return;
        }
        Flow.begin()
            .bg(() -> {
                try {
                    if (Desktop.isDesktopSupported() && Desktop.getDesktop()
                                                               .isSupported(Desktop.Action.OPEN)) {
                        Desktop.getDesktop()
                               .open(file);
                    } else {
                        log.warn("Desktop OPEN action not supported on this platform — cannot launch default player for {}", absolutePath);
                    }
                } catch (Exception e) {
                    log.warn("Failed to open {} in the OS default player", absolutePath, e);
                }
            })
            .run();
    }

    @Override
    public void onRowShown(PhotoGridRowController row, List<GridCellData> photos) {
        requestForScreen(photos);
        RowInfo rowInfo = getRowInfo(row, photos, visiblePhotoCells, photoGridModel.snapshot());
        Flow.begin()
            .cancelledBy(rowInfo.snapshot())
            .fx(() -> {
                if (rowInfo.myShowToken() != row.getShowToken()) {
                    return; // this row now shows different photos — discard
                }
                for (GridCellData photo : photos) {
                    row.applyImage(photo);
                }
                for (GridCellController cell : row.getCellControllers()) {
                    cell.setOnSelectionClick(this::handleSelectionClick);
                    cell.setSelectedMediaIdsSupplier(() -> selectedMediaIds);
                    cell.setViewContextSupplier(() -> viewContext);
                    GridCellData shown = cell.getGridCellData();
                    if (shown != null) {
                        cell.setSelected(selectedMediaIds.contains(shown.mediaId()));
                    }
                }
            })
            .run();
    }

    private void handleSelectionClick(GridCellData data, boolean shiftHeld) {
        long clickedId = data.mediaId();
        if (shiftHeld && selectionAnchorId != null) {
            selectRange(selectionAnchorId, clickedId);
        } else {
            toggleSingle(clickedId);
            selectionAnchorId = clickedId;
        }
        refreshSelectionVisuals();
    }

    private void toggleSingle(long mediaId) {
        if (!selectedMediaIds.remove(mediaId)) {
            selectedMediaIds.add(mediaId);
        }
    }

    private void selectRange(long anchorId, long clickedId) {
        Integer anchorIdx  = photoGridModel.indexById(anchorId);
        Integer clickedIdx = photoGridModel.indexById(clickedId);
        if (anchorIdx == null || clickedIdx == null) {
            toggleSingle(clickedId); // anchor no longer in the current result set — fall back
            return;
        }
        int lo = Math.min(anchorIdx, clickedIdx);
        int hi = Math.max(anchorIdx, clickedIdx);
        for (GridCellData data : photoGridModel.photosSlice(lo, hi + 1)) {
            selectedMediaIds.add(data.mediaId());
        }
    }

    private Map<Long, Node> visibleTiles() {
        Map<Long, Node> tiles = new HashMap<>();
        visiblePhotoCells.forEach((id, cell) -> {
            GridCellData shown = cell.getGridCellData();
            if (shown != null && shown.mediaId() == id && isShownInGrid(cell.cellRoot)) {
                tiles.put(id, cell.cellRoot);
            }
        });
        return tiles;
    }

    private boolean isShownInGrid(Node node) {
        for (Node n = node; n != null; n = n.getParent()) {
            if (n == listView) {
                return true;
            }
            if (!n.isVisible()) {
                return false;
            }
        }
        return false;
    }

    private void replaceSelection(Set<Long> mediaIds) {
        selectedMediaIds.clear();
        selectedMediaIds.addAll(mediaIds);
        selectionAnchorId = mediaIds.stream()
                                    .findFirst()
                                    .orElse(null);
        refreshSelectionVisuals();
    }

    private void refreshSelectionVisuals() {
        visiblePhotoCells.forEach((id, cell) -> cell.setSelected(selectedMediaIds.contains(id)));
    }

    private void clearSelection() {
        selectedMediaIds.clear();
        selectionAnchorId = null;
    }

    public static RowInfo getRowInfo(PhotoGridRowController row,
                                     List<GridCellData> photos,
                                     Map<Long, GridCellController> visiblePhotoCells,
                                     CancellationToken.Snapshot snapshot) {
        for (GridCellController cell : row.getCellControllers()) {
            GridCellData shown = cell.getGridCellData();
            if (shown != null) {
                visiblePhotoCells.put(shown.mediaId(), cell);
            }
        }

        long myShowToken = row.getShowToken();
        List<Long> ids = photos.stream()
                               .map(GridCellData::mediaId)
                               .toList();
        return new RowInfo(snapshot, myShowToken, ids);
    }

    public void displayError(String message) {
        photoCountLabel.setText(message);
    }

    @Override
    public void onThumbnailReady(ThumbnailsReadyEvent event) {
        thumbnailUtils.updateThumbnailImage(visiblePhotoCells, id -> {
            Integer idx = photoGridModel.indexById(id);
            return idx == null ? null : photoGridModel.photosSlice(idx, idx + 1)
                                                      .getFirst();
        }, event);
    }

    public record RowInfo(CancellationToken.Snapshot snapshot, long myShowToken, List<Long> ids) {}

    @Override
    public void onRowHidden(PhotoGridRowController row, List<GridCellData> previousPhotos) {
        for (GridCellData photo : previousPhotos) {
            visiblePhotoCells.remove(photo.mediaId());
        }
        thumbnailService.deprioritize(previousPhotos.stream()
                                                    .map(GridCellData::mediaId)
                                                    .toList());
    }

    private void requestForScreen(List<GridCellData> photos) {
        List<Long> wanted = new ArrayList<>();
        for (GridCellData photo : photos) {
            if (!photo.thumbnail().isPending()) {
                continue;
            }
            if (thumbnailService.isFailed(photo.mediaId())) {
                photo.thumbnail().setUnavailable();
            } else {
                wanted.add(photo.mediaId());
            }
        }
        if (!wanted.isEmpty()) {
            thumbnailService.prioritize(wanted);
        }
    }

    private void openSlideshow(List<Media> photos, int startIndex) {
        UiUtils.openSlideshow(photos, startIndex, viewContext, listView.getScene(), fxmlLoader);
    }
}
