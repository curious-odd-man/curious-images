package com.github.curiousoddman.curious_images.ui.nodes.photogrid;

import javafx.animation.AnimationTimer;
import javafx.application.Platform;
import javafx.geometry.BoundingBox;
import javafx.geometry.Bounds;
import javafx.geometry.Point2D;
import javafx.scene.Node;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollBar;
import javafx.scene.control.skin.VirtualFlow;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.shape.Rectangle;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Drag-a-frame multi-selection over the virtualized media grid.
 * <p>
 * Positions are kept in "content" coordinates (viewport y + scroll offset), so the frame stays
 * anchored while the list scrolls. Only visible tiles exist as nodes, so each tile's bounds are
 * remembered as it is seen during the drag; that keeps tiles scrolled out of view selected.
 * <p>
 * A plain drag replaces the selection, Ctrl/Cmd/Shift + drag adds to it, and a plain click on
 * empty space clears it.
 */
public class RubberBandSelection {
    private static final double DRAG_THRESHOLD   = 6;
    private static final double AUTOSCROLL_ZONE  = 30;
    private static final double AUTOSCROLL_SPEED = 12;

    private final ListView<?>               listView;
    private final Rectangle                 frame;
    private final Supplier<Map<Long, Node>> visibleTiles;
    private final Supplier<Set<Long>>       currentSelection;
    private final Consumer<Set<Long>>       selectionConsumer;

    private final Map<Long, Bounds> seenTiles = new HashMap<>();
    private final Set<Long>         base      = new LinkedHashSet<>();

    private final AnimationTimer autoScroll = new AnimationTimer() {
        @Override
        public void handle(long now) {
            scrollIfNearEdge();
        }
    };

    private boolean pressed;
    private boolean dragging;
    private boolean additive;
    private boolean pressedOnTile;
    private double  anchorX;
    private double  anchorContentY;
    private double  mouseX;
    private double  mouseY;

    /**
     * @param frame            drawn on an overlay with the same origin and size as {@code listView}
     * @param visibleTiles     media id to tile node, for the tiles currently on screen
     * @param currentSelection the selection as it is when a drag starts
     */
    public RubberBandSelection(ListView<?> listView,
                               Rectangle frame,
                               Supplier<Map<Long, Node>> visibleTiles,
                               Supplier<Set<Long>> currentSelection,
                               Consumer<Set<Long>> selectionConsumer) {
        this.listView = listView;
        this.frame = frame;
        this.visibleTiles = visibleTiles;
        this.currentSelection = currentSelection;
        this.selectionConsumer = selectionConsumer;

        listView.addEventFilter(MouseEvent.MOUSE_PRESSED, this::onPressed);
        listView.addEventFilter(MouseEvent.MOUSE_DRAGGED, this::onDragged);
        listView.addEventFilter(MouseEvent.MOUSE_RELEASED, this::onReleased);
        listView.addEventFilter(MouseEvent.MOUSE_CLICKED, this::onClicked);
        listView.addEventFilter(ScrollEvent.SCROLL, e -> {
            if (dragging) {
                Platform.runLater(this::update);
            }
        });
    }

    private void onPressed(MouseEvent e) {
        dragging = false;
        pressed = e.getButton() == MouseButton.PRIMARY && !isOnScrollBar(e.getTarget());
        if (!pressed) {
            return;
        }
        additive = e.isControlDown() || e.isMetaDown() || e.isShiftDown();
        pressedOnTile = isOnTile(e.getTarget());
        anchorX = e.getX();
        anchorContentY = e.getY() + scrollOffset();
        mouseX = e.getX();
        mouseY = e.getY();
    }

    private void onDragged(MouseEvent e) {
        if (!pressed) {
            return;
        }
        mouseX = e.getX();
        mouseY = e.getY();
        if (!dragging) {
            if (Math.hypot(mouseX - anchorX, mouseY + scrollOffset() - anchorContentY) < DRAG_THRESHOLD) {
                return;
            }
            dragging = true;
            seenTiles.clear();
            base.clear();
            if (additive) {
                base.addAll(currentSelection.get());
            }
            frame.setVisible(true);
            autoScroll.start();
        }
        update();
        e.consume();
    }

    private void onReleased(MouseEvent e) {
        pressed = false;
        if (dragging) {
            update();
            autoScroll.stop();
            frame.setVisible(false);
        }
    }

    private void onClicked(MouseEvent e) {
        if (dragging) {
            // The click that ends a drag must not open the photo under the cursor
            dragging = false;
            e.consume();
        } else if (e.getButton() == MouseButton.PRIMARY && e.isStillSincePress()
                && !additive && !pressedOnTile && !isOnScrollBar(e.getTarget())) {
            selectionConsumer.accept(Set.of());
        }
    }

    private void update() {
        if (!frame.isVisible()) {
            return;
        }
        double offset = scrollOffset();
        double x      = Math.clamp(mouseX, 0, listView.getWidth());
        double y      = Math.clamp(mouseY, 0, listView.getHeight()) + offset;

        Bounds selectionBounds = new BoundingBox(Math.min(anchorX, x), Math.min(anchorContentY, y),
                Math.abs(x - anchorX), Math.abs(y - anchorContentY));

        visibleTiles.get()
                    .forEach((id, tile) -> {
                        Bounds b = listView.sceneToLocal(tile.localToScene(tile.getBoundsInLocal()));
                        seenTiles.put(id, new BoundingBox(b.getMinX(), b.getMinY() + offset, b.getWidth(), b.getHeight()));
                    });

        Set<Long> selection = new LinkedHashSet<>(base);
        seenTiles.forEach((id, bounds) -> {
            if (bounds.intersects(selectionBounds)) {
                selection.add(id);
            }
        });
        selectionConsumer.accept(selection);

        frame.setX(selectionBounds.getMinX());
        frame.setY(selectionBounds.getMinY() - offset);
        frame.setWidth(selectionBounds.getWidth());
        frame.setHeight(selectionBounds.getHeight());
    }

    private void scrollIfNearEdge() {
        VirtualFlow<?> flow = virtualFlow();
        if (flow == null) {
            return;
        }
        if (mouseY < AUTOSCROLL_ZONE) {
            flow.scrollPixels(-AUTOSCROLL_SPEED);
        } else if (mouseY > listView.getHeight() - AUTOSCROLL_ZONE) {
            flow.scrollPixels(AUTOSCROLL_SPEED);
        } else {
            return;
        }
        update();
    }

    /**
     * Pixels scrolled from the top; exact because the grid uses a fixed row height.
     */
    private double scrollOffset() {
        VirtualFlow<?> flow = virtualFlow();
        if (flow == null) {
            return 0;
        }
        ListCell<?> first = (ListCell<?>) flow.getFirstVisibleCell();
        if (first == null) {
            return 0;
        }
        double cellTop = listView.sceneToLocal(first.localToScene(0, 0))
                                 .getY();
        return first.getIndex() * listView.getFixedCellSize() - cellTop;
    }

    private VirtualFlow<?> virtualFlow() {
        return (VirtualFlow<?>) listView.lookup(".virtual-flow");
    }

    private boolean isOnScrollBar(Object target) {
        for (Node n = (Node) target; n != null && n != listView; n = n.getParent()) {
            if (n instanceof ScrollBar) {
                return true;
            }
        }
        return false;
    }

    private boolean isOnTile(Object target) {
        Set<Node> tiles = new LinkedHashSet<>(visibleTiles.get()
                                                          .values());
        for (Node n = (Node) target; n != null && n != listView; n = n.getParent()) {
            if (tiles.contains(n)) {
                return true;
            }
        }
        return false;
    }
}
