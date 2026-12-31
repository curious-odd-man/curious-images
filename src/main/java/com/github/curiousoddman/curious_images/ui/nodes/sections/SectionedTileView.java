package com.github.curiousoddman.curious_images.ui.nodes.sections;

import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.input.MouseButton;
import org.kordamp.ikonli.javafx.FontIcon;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Collapsible titled sections of tiles that only builds what is on screen: each row of tiles is a
 * list row, and a row's tiles are reused for other items while scrolling. A tile therefore has to
 * take all of its state from the item it is asked to show. To be used on the FX thread only.
 */
public class SectionedTileView<T> extends ListView<SectionedTileView.Row<T>> {
    private static final double GAP    = 8;
    private static final PseudoClass DROP       = PseudoClass.getPseudoClass("drop");
    private static final PseudoClass DROP_FIRST = PseudoClass.getPseudoClass("drop-first");
    private static final PseudoClass DROP_LAST  = PseudoClass.getPseudoClass("drop-last");
    private static final double MARGIN = 40; // list padding and scrollbar

    /**
     * @param key     identifies the section across updates, to remember whether it is collapsed
     * @param actions builds the controls shown next to the title, may be {@code null}
     */
    public record Section<T>(Object key, String title, Supplier<Node> actions, List<T> items) {}

    public record Row<T>(Section<T> section, List<T> items) {
        boolean isHeader() {
            return items == null;
        }
    }

    public interface Tile<T> {
        Node node();

        void show(T item);

        /**
         * The tile no longer shows {@code item}.
         */
        void hide(T item);
    }

    private final Supplier<Tile<T>> tileFactory;
    private final Set<Object>       collapsed = new HashSet<>();
    private       List<Section<T>>  sections  = List.of();
    private       double            tileWidth;
    private       int               columns   = 1;

    private Predicate<Object>          dragAllowed = key -> false;
    private BiConsumer<Object, Object> onSectionDrop;
    private Object                     dropTarget;

    public SectionedTileView(double tileWidth, Supplier<Tile<T>> tileFactory) {
        this.tileWidth = tileWidth;
        this.tileFactory = tileFactory;
        setFocusTraversable(false);
        getStyleClass().add("transparent-background");
        setCellFactory(list -> new RowCell());
        widthProperty().addListener((obs, old, width) -> {
            if (columnsFor(width.doubleValue()) != columns) {
                Platform.runLater(this::layoutRows);
            }
        });
    }

    /**
     * Lets the user drag a section onto another one by a handle in its header.
     *
     * @param allowed which sections can be dragged and dropped onto
     * @param onDrop  receives the keys of the dragged section and of the one it was released over
     */
    public void enableSectionDrag(Predicate<Object> allowed, BiConsumer<Object, Object> onDrop) {
        dragAllowed = allowed;
        onSectionDrop = onDrop;
        refresh();
    }

    boolean acceptsDrag(Object key) {
        return key != null && dragAllowed.test(key);
    }

    void setDropTarget(Object key) {
        dropTarget = key;
        lookupAll(".list-cell").forEach(cell -> {
            if (cell instanceof SectionedTileView<?>.RowCell rowCell) {
                rowCell.frame();
            }
        });
    }

    /** The section whose header or tiles are at this point, or {@code null}. */
    Object sectionKeyAt(double sceneX, double sceneY) {
        if (!localToScene(getBoundsInLocal()).contains(sceneX, sceneY)) {
            return null;
        }
        for (Node node : lookupAll(".list-cell")) {
            if (node instanceof SectionedTileView<?>.RowCell cell && cell.isVisible() && !cell.isEmpty()
                    && cell.localToScene(cell.getBoundsInLocal()).contains(sceneX, sceneY)) {
                return cell.getItem().section().key();
            }
        }
        return null;
    }

    /** Shows these sections; the scroll position is kept. */
    public void setSections(List<Section<T>> newSections) {
        sections = List.copyOf(newSections);
        layoutRows();
    }

    private int columnsFor(double width) {
        return Math.max(1, (int) ((width - MARGIN + GAP) / (tileWidth + GAP)));
    }

    private void layoutRows() {
        columns = columnsFor(getWidth());
        List<Row<T>> rows = new ArrayList<>();
        for (Section<T> section : sections) {
            rows.add(new Row<>(section, null));
            if (!collapsed.contains(section.key())) {
                for (int i = 0; i < section.items()
                                           .size(); i += columns) {
                    rows.add(new Row<>(section, section.items()
                                                       .subList(i, Math.min(i + columns, section.items()
                                                                                                .size()))));
                }
            }
        }
        // Replaced one by one: setting the whole list would jump back to the top
        for (int i = 0; i < rows.size(); i++) {
            if (i >= getItems().size()) {
                getItems().addAll(rows.subList(i, rows.size()));
                break;
            }
            if (!Objects.equals(getItems().get(i), rows.get(i))) {
                getItems().set(i, rows.get(i));
            }
        }
        if (getItems().size() > rows.size()) {
            getItems().remove(rows.size(), getItems().size());
        }
        refresh();
    }

    private void toggle(Object key) {
        if (!collapsed.remove(key)) {
            collapsed.add(key);
        }
        layoutRows();
    }

    /**
     * Tiles may turn out wider than expected (wide buttons, another font).
     */
    private void widen(double width) {
        if (width > tileWidth) {
            tileWidth = width;
            layoutRows();
        }
    }

    private class RowCell extends ListCell<Row<T>> {
        private final HBox          tileBox = new HBox(GAP);
        private final List<Tile<T>> tiles   = new ArrayList<>();
        private final List<T>       shown   = new ArrayList<>();

        private RowCell() {
            getStyleClass().add("section-row");
            setStyle("-fx-background-color: transparent;");
        }

        /**
         * Frames the section that would receive the dragged one. The border is always there, just
         * transparent, so that nothing moves when it shows up.
         */
        private void frame() {
            Row<T>  row    = getItem();
            boolean framed = !isEmpty() && row != null && row.section().key().equals(dropTarget);
            int     next   = getIndex() + 1;
            boolean last   = framed && (next >= getListView().getItems().size()
                    || !getListView().getItems().get(next).section().key().equals(dropTarget));
            pseudoClassStateChanged(DROP, framed);
            pseudoClassStateChanged(DROP_FIRST, framed && row.isHeader());
            pseudoClassStateChanged(DROP_LAST, last);
        }

        @Override
        protected void updateItem(Row<T> row, boolean empty) {
            super.updateItem(row, empty);
            List<T> items = empty || row == null || row.isHeader() ? List.of() : row.items();
            for (int i = 0; i < shown.size(); i++) {
                if (i >= items.size() || !Objects.equals(shown.get(i), items.get(i))) {
                    tiles.get(i)
                         .hide(shown.get(i));
                }
            }
            shown.clear();
            frame();

            if (empty || row == null) {
                setGraphic(null);
                return;
            }
            if (row.isHeader()) {
                setGraphic(header(row.section()));
                return;
            }
            while (tiles.size() < items.size()) {
                Tile<T> tile = tileFactory.get();
                tiles.add(tile);
                tileBox.getChildren()
                       .add(tile.node());
            }
            for (int i = 0; i < tiles.size(); i++) {
                Node    node    = tiles.get(i)
                                       .node();
                boolean present = i < items.size();
                node.setVisible(present);
                node.setManaged(present);
                if (present) {
                    tiles.get(i)
                         .show(items.get(i));
                    shown.add(items.get(i));
                }
            }
            setGraphic(tileBox);
            Node first = tiles.getFirst()
                              .node();
            Platform.runLater(() -> widen(first.prefWidth(-1)));
        }

        private Node header(Section<T> section) {
            Button arrow = new Button(collapsed.contains(section.key()) ? "▸" : "▾");
            arrow.setFocusTraversable(false);
            arrow.setTooltip(new Tooltip(collapsed.contains(section.key()) ? "Expand" : "Collapse"));
            arrow.setOnAction(e -> toggle(section.key()));
            Label title = new Label(section.title());
            title.getStyleClass()
                 .add("bold-label");
            title.setOnMouseClicked(e -> toggle(section.key()));
            HBox header = new HBox(GAP, arrow);
            if (acceptsDrag(section.key())) {
                header.getChildren().add(dragHandle(section.key()));
            }
            header.getChildren().add(title);
            header.setAlignment(Pos.CENTER_LEFT);
            if (section.actions() != null) {
                header.getChildren()
                      .add(section.actions()
                                  .get());
            }
            return header;
        }

        private Button dragHandle(Object key) {
            Button handle = new Button();
            handle.setGraphic(new FontIcon("bi-arrows-move"));
            handle.setFocusTraversable(false);
            handle.setCursor(Cursor.MOVE);
            handle.setTooltip(new Tooltip("Drag onto another group to merge them (right click cancels)"));
            handle.setOnDragDetected(e -> {
                if (e.getButton() == MouseButton.PRIMARY) {
                    new SectionDrag(SectionedTileView.this, key, onSectionDrop);
                    e.consume();
                }
            });
            return handle;
        }
    }
}
