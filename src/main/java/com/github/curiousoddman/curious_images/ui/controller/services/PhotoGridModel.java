package com.github.curiousoddman.curious_images.ui.controller.services;

import com.github.curiousoddman.curious_images.model.GridCellData;
import com.github.curiousoddman.curious_images.model.Media;
import com.github.curiousoddman.curious_images.util.CollectionUtils;
import com.github.curiousoddman.curious_images.util.async.CancellationToken;

import java.util.List;
import java.util.Map;

public class PhotoGridModel {
    private final CancellationToken cancellationToken = new CancellationToken();

    private List<GridCellData> cells     = List.of();
    private Map<Long, Integer> cellIndex = Map.of();

    /**
     * Invalidates any snapshot taken before this call (superseding whatever load or row-show was
     * in flight) and returns a fresh, valid one for the new unit of work.
     */
    public CancellationToken.Snapshot invalidate() {
        return cancellationToken.cancelAndSnapshot();
    }

    /**
     * A snapshot of the current state, for guards that just need to detect later invalidation.
     */
    public CancellationToken.Snapshot snapshot() {
        return cancellationToken.snapshot();
    }

    public void setCells(List<GridCellData> cells) {
        this.cells = List.copyOf(cells);
        this.cellIndex = CollectionUtils.getIdToIndexMap(cells, GridCellData::mediaId);
    }

    public void clear() {
        cells = List.of();
        cellIndex = Map.of();
        invalidate();
    }

    public List<GridCellData> cells() {
        return cells.stream()
                    .toList();
    }

    public int size() {
        return cells.size();
    }

    public List<GridCellData> photosSlice(int offset, int bound) {
        return cells.subList(offset, Math.min(bound, size()));
    }

    public Integer indexById(long id) {
        return cellIndex.get(id);
    }

    public List<Media> media() {
        return cells.stream()
                    .map(GridCellData::media)
                    .toList();
    }
}