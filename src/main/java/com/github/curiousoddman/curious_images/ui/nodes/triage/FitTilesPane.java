package com.github.curiousoddman.curious_images.ui.nodes.triage;

import javafx.geometry.Bounds;
import javafx.scene.Node;
import javafx.scene.layout.Pane;

import java.util.List;

/**
 * Shows its {@link PhotoTile}s as large as possible within the visible part of the scroll pane
 * around it. Use {@link #setViewport} to tell it how much that is.
 */
public class FitTilesPane extends Pane {
    private static final double PADDING = 8;
    private static final double GAP     = 6;

    private double viewportWidth;
    private double viewportHeight;
    private double zoom = 1;
    private double contentHeight;

    public void setViewport(Bounds viewport) {
        viewportWidth = viewport.getWidth();
        viewportHeight = viewport.getHeight();
        requestLayout();
    }

    public double zoom() {
        return zoom;
    }

    public void setZoom(double newZoom) {
        zoom = newZoom;
        requestLayout();
    }

    @Override
    protected double computePrefWidth(double height) {
        return 0; // the scroll pane decides the width
    }

    @Override
    protected double computePrefHeight(double width) {
        return contentHeight;
    }

    @Override
    protected void layoutChildren() {
        List<Node> nodes = getChildren();
        List<Double> aspects = nodes.stream()
                                    .map(node -> ((PhotoTile) node).aspect())
                                    .toList();
        List<FitTilesLayout.Tile> tiles = FitTilesLayout.arrange(aspects,
                viewportWidth - 2 * PADDING, viewportHeight - 2 * PADDING, GAP, PhotoTile.FRAME, zoom);

        double bottom = 0;
        for (int i = 0; i < tiles.size(); i++) {
            FitTilesLayout.Tile tile = tiles.get(i);
            nodes.get(i)
                 .resizeRelocate(PADDING + tile.x(), PADDING + tile.y(), tile.width(), tile.height());
            bottom = Math.max(bottom, tile.y() + tile.height());
        }
        double needed = tiles.isEmpty() ? 0 : bottom + 2 * PADDING;
        if (Math.abs(needed - contentHeight) > 0.5) {
            contentHeight = needed;
            requestParentLayout();
        }
    }
}
