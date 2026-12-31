package com.github.curiousoddman.curious_images.ui.nodes.triage;

import java.util.ArrayList;
import java.util.List;

/**
 * Places photos of different shapes in rows of equal height, as large as they can be while all of
 * them still fit into the given area.
 */
public final class FitTilesLayout {

    private FitTilesLayout() {}

    /** Outer bounds of one tile, frame included. */
    public record Tile(double x, double y, double width, double height) {}

    /**
     * @param aspects width / height of each photo, in display order
     * @param inset   frame around each photo, on every side
     * @param zoom    1 fits everything; more makes the photos larger, so that they need scrolling
     */
    public static List<Tile> arrange(List<Double> aspects, double width, double height, double gap, double inset,
                              double zoom) {
        if (aspects.isEmpty() || width <= 2 * inset || height <= 2 * inset) {
            return List.of();
        }
        double low  = 1;
        double high = height - 2 * inset;
        for (int i = 0; i < 40; i++) {
            double middle = (low + high) / 2;
            if (totalHeight(place(aspects, width, middle, gap, inset), gap) <= height) {
                low = middle;
            } else {
                high = middle;
            }
        }
        List<List<Tile>> rows = place(aspects, width, Math.max(1, Math.floor(low * zoom)), gap, inset);

        List<Tile> tiles = new ArrayList<>(aspects.size());
        double     top   = Math.max(0, (height - totalHeight(rows, gap)) / 2);
        for (List<Tile> row : rows) {
            double y = top;
            row.forEach(tile -> tiles.add(new Tile(tile.x(), y + tile.y(), tile.width(), tile.height())));
            top += rowHeight(row) + gap;
        }
        return tiles;
    }

    /** The rows, each centred, with tile positions relative to the top of the row. */
    private static List<List<Tile>> place(List<Double> aspects, double width, double photoHeight, double gap,
                                          double inset) {
        List<List<Tile>> placed = new ArrayList<>();
        int              index  = 0;
        for (List<Double> row : rows(aspects, width, photoHeight, gap, inset)) {
            List<Double> heights = new ArrayList<>(row.size());
            for (double tileWidth : row) {
                // A panorama wider than the area is limited by the width, so it gets less height
                heights.add(Math.min(photoHeight, (tileWidth - 2 * inset) / aspects.get(index++)) + 2 * inset);
            }
            double rowHeight = heights.stream()
                                      .mapToDouble(Double::doubleValue)
                                      .max()
                                      .orElse(0);
            double rowWidth = row.stream()
                                 .mapToDouble(Double::doubleValue)
                                 .sum() + gap * (row.size() - 1);
            double     x     = Math.max(0, (width - rowWidth) / 2);
            List<Tile> tiles = new ArrayList<>(row.size());
            for (int i = 0; i < row.size(); i++) {
                tiles.add(new Tile(x, (rowHeight - heights.get(i)) / 2, row.get(i), heights.get(i)));
                x += row.get(i) + gap;
            }
            placed.add(tiles);
        }
        return placed;
    }

    /** The tile widths of each row, filling a row before starting the next. */
    private static List<List<Double>> rows(List<Double> aspects, double width, double photoHeight, double gap,
                                    double inset) {
        List<List<Double>> rows = new ArrayList<>();
        List<Double>       row  = new ArrayList<>();
        double             used = 0;
        for (double aspect : aspects) {
            double tileWidth = Math.min(width, photoHeight * aspect + 2 * inset);
            if (!row.isEmpty() && used + gap + tileWidth > width) {
                rows.add(row);
                row = new ArrayList<>();
                used = 0;
            }
            used += (row.isEmpty() ? 0 : gap) + tileWidth;
            row.add(tileWidth);
        }
        rows.add(row);
        return rows;
    }

    private static double rowHeight(List<Tile> row) {
        return row.stream()
                  .mapToDouble(tile -> 2 * tile.y() + tile.height())
                  .max()
                  .orElse(0);
    }

    private static double totalHeight(List<List<Tile>> rows, double gap) {
        return rows.stream()
                   .mapToDouble(FitTilesLayout::rowHeight)
                   .sum() + (rows.size() - 1) * gap;
    }
}
