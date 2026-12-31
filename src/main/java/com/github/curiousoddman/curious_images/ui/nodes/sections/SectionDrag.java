package com.github.curiousoddman.curious_images.ui.nodes.sections;

import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.event.EventHandler;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.ScrollBar;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.util.Duration;

import java.util.Objects;
import java.util.function.BiConsumer;

/**
 * One drag of a section onto another one, from pressing the handle to releasing the button. Right
 * click or Esc cancels. Built on plain mouse events: the system's drag and drop does not let the
 * app decide what a right click does.
 */
class SectionDrag {
    private static final double EDGE        = 40;
    private static final double SCROLL_STEP = 0.02;

    private final SectionedTileView<?>       view;
    private final Scene                      scene;
    private final Object                     source;
    private final BiConsumer<Object, Object> onDrop;
    private final Cursor                     previousCursor;
    private final Timeline                   autoScroll;

    private final EventHandler<MouseEvent> mouse = this::onMouse;
    private final EventHandler<KeyEvent>   keys  = this::onKey;

    private double sceneX;
    private double sceneY;
    private Object target;

    SectionDrag(SectionedTileView<?> view, Object source, BiConsumer<Object, Object> onDrop) {
        this.view = view;
        this.scene = view.getScene();
        this.source = source;
        this.onDrop = onDrop;
        previousCursor = scene.getCursor();
        scene.setCursor(Cursor.MOVE);
        scene.addEventFilter(MouseEvent.ANY, mouse);
        scene.addEventFilter(KeyEvent.KEY_PRESSED, keys);
        autoScroll = new Timeline(new KeyFrame(Duration.millis(30), e -> scrollNearEdges()));
        autoScroll.setCycleCount(Animation.INDEFINITE);
        autoScroll.play();
    }

    private void onMouse(MouseEvent e) {
        if (e.getEventType() == MouseEvent.MOUSE_DRAGGED) {
            sceneX = e.getSceneX();
            sceneY = e.getSceneY();
            updateTarget();
        } else if (e.getEventType() == MouseEvent.MOUSE_PRESSED && e.getButton() == MouseButton.SECONDARY) {
            swallowContextMenu();
            end();
            e.consume();
        } else if (e.getEventType() == MouseEvent.MOUSE_RELEASED && e.getButton() == MouseButton.PRIMARY) {
            sceneX = e.getSceneX();
            sceneY = e.getSceneY();
            updateTarget();
            Object dropped = target;
            end();
            if (dropped != null) {
                onDrop.accept(source, dropped);
            }
        } else if (e.getEventType() == MouseEvent.MOUSE_MOVED) {
            end(); // moved without a button held: the release was lost
        }
    }

    private void onKey(KeyEvent e) {
        if (e.getCode() == KeyCode.ESCAPE) {
            end();
            e.consume();
        }
    }

    private void updateTarget() {
        Object key = view.sectionKeyAt(sceneX, sceneY);
        if (Objects.equals(key, source) || !view.acceptsDrag(key)) {
            key = null;
        }
        if (!Objects.equals(key, target)) {
            target = key;
            view.setDropTarget(key);
        }
    }

    /** Keeps scrolling while the mouse rests at the top or bottom, to reach other sections. */
    private void scrollNearEdges() {
        double y = view.sceneToLocal(sceneX, sceneY)
                       .getY();
        if (sceneY == 0 || y >= EDGE && y <= view.getHeight() - EDGE) {
            return;
        }
        for (Node node : view.lookupAll(".scroll-bar")) {
            if (node instanceof ScrollBar bar && bar.getOrientation() == javafx.geometry.Orientation.VERTICAL
                    && bar.isVisible()) {
                double step = y < EDGE ? -SCROLL_STEP : SCROLL_STEP;
                bar.setValue(Math.clamp(bar.getValue() + step, bar.getMin(), bar.getMax()));
                updateTarget();
            }
        }
    }

    /** The right click that cancels must not also open the menu of whatever is underneath. */
    private void swallowContextMenu() {
        Scene s = scene;
        EventHandler<ContextMenuEvent> swallow = ContextMenuEvent::consume;
        s.addEventFilter(ContextMenuEvent.CONTEXT_MENU_REQUESTED, swallow);
        s.addEventFilter(MouseEvent.MOUSE_PRESSED, new EventHandler<>() {
            private boolean cancellingClick = true;

            @Override
            public void handle(MouseEvent e) {
                if (cancellingClick) {
                    cancellingClick = false; // the very press that cancelled
                    return;
                }
                s.removeEventFilter(ContextMenuEvent.CONTEXT_MENU_REQUESTED, swallow);
                s.removeEventFilter(MouseEvent.MOUSE_PRESSED, this);
            }
        });
    }

    private void end() {
        autoScroll.stop();
        scene.removeEventFilter(MouseEvent.ANY, mouse);
        scene.removeEventFilter(KeyEvent.KEY_PRESSED, keys);
        scene.setCursor(previousCursor);
        view.setDropTarget(null);
    }
}
