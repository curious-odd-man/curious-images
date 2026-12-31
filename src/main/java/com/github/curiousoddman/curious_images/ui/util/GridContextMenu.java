package com.github.curiousoddman.curious_images.ui.util;

import com.github.curiousoddman.curious_images.domain.common.MediaRotationService;
import com.github.curiousoddman.curious_images.domain.common.MetadataEditService;
import com.github.curiousoddman.curious_images.domain.customalbum.CustomAlbumPhotoAdditionService;
import com.github.curiousoddman.curious_images.domain.library.MissingMediaService;
import com.github.curiousoddman.curious_images.model.Media;
import com.github.curiousoddman.curious_images.model.Rotate;
import com.github.curiousoddman.curious_images.model.ViewContext;
import com.github.curiousoddman.curious_images.persistence.AlbumPhotoRepository;
import com.github.curiousoddman.curious_images.persistence.CustomAlbumPhotoRepository;
import com.github.curiousoddman.curious_images.persistence.CustomAlbumRepository;
import com.github.curiousoddman.curious_images.persistence.FaceRepository;
import com.github.curiousoddman.curious_images.persistence.FolderRepository;
import com.github.curiousoddman.curious_images.persistence.MediaRepository;
import com.github.curiousoddman.curious_images.ui.nodes.LibraryTreeNode;
import com.github.curiousoddman.curious_images.ui.nodes.NodePayload;
import com.github.curiousoddman.curious_images.util.ExplorerUtils;
import com.github.curiousoddman.curious_images.util.async.Flow;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.TreeItem;
import javafx.scene.input.ContextMenuEvent;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NonNull;
import org.kordamp.ikonli.javafx.FontIcon;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static org.kordamp.ikonli.bootstrapicons.BootstrapIcons.ARROW_CLOCKWISE;
import static org.kordamp.ikonli.bootstrapicons.BootstrapIcons.ARROW_COUNTERCLOCKWISE;
import static org.kordamp.ikonli.bootstrapicons.BootstrapIcons.ARROW_REPEAT;
import static org.kordamp.ikonli.bootstrapicons.BootstrapIcons.FOLDER_SYMLINK;
import static org.kordamp.ikonli.bootstrapicons.BootstrapIcons.IMAGES;

@Component
@RequiredArgsConstructor
public class GridContextMenu {

    private final MediaRotationService            photoRotationService;
    private final MissingMediaService             missingMediaService;
    private final MediaActions                    mediaActions;
    private final MetadataEditService             metadataEditService;
    private final CustomAlbumRepository           customAlbumRepository;
    private final CustomAlbumPhotoAdditionService customAlbumPhotoAdditionService;
    private final MediaRepository                 mediaRepository;
    private final FolderRepository                folderRepository;
    private final AlbumPhotoRepository            albumPhotoRepository;
    private final CustomAlbumPhotoRepository      customAlbumPhotoRepository;
    private final FaceRepository                  faceRepository;

    public ContextMenu show(Media media, Parent parent, ContextMenuEvent e, ViewContext context, Runnable onRemoved) {
        if (media == null) {
            return null;
        }
        ContextMenu contextMenu = new ContextMenu();
        if (missingMediaService.isMissing(media.getId())) {
            contextMenu.getItems()
                       .addAll(missingItems(parent, Set.of(media.getId()), onRemoved, ""));
            contextMenu.show(parent, e.getScreenX(), e.getScreenY());
            return contextMenu;
        }

        FontIcon graphicArrowClockwise = new FontIcon(ARROW_CLOCKWISE);
        MenuItem rotateCw              = new MenuItem("Rotate 90°", graphicArrowClockwise);
        rotateCw.setOnAction(ev -> rotateCurrentPhoto(media, Rotate.ROTATE_CW));

        FontIcon graphicArrowCounterClockwise = new FontIcon(ARROW_COUNTERCLOCKWISE);
        MenuItem rotateCcw                    = new MenuItem("Rotate 90°", graphicArrowCounterClockwise);
        rotateCcw.setOnAction(ev -> rotateCurrentPhoto(media, Rotate.ROTATE_CCW));

        MenuItem rotate180 = new MenuItem("Rotate 180°", new FontIcon(ARROW_REPEAT));
        rotate180.setOnAction(ev -> rotateCurrentPhoto(media, Rotate.ROTATE_180));

        MenuItem setRotation = getMenuItem(media, parent);

        MenuItem setCaptureDate = new MenuItem("Set capture date...", new FontIcon("bi-calendar-event"));
        setCaptureDate.setOnAction(ev -> MetadataEditDialogs
                .askCaptureDate(parent.getScene()
                                      .getWindow(), media.getCaptureDate())
                .ifPresent(dateTime -> Flow.begin()
                                           .bg(() -> metadataEditService.setCaptureDate(media.getId(), dateTime))
                                           .report("Could not set the capture date")));

        MenuItem reveal = new MenuItem("Reveal in Explorer", new FontIcon(FOLDER_SYMLINK));
        reveal.setOnAction(ev -> ExplorerUtils.revealInExplorer(media.getAbsolutePath()));

        MenuItem addToAlbum = new MenuItem("Add to Album...", new FontIcon(IMAGES));
        // Custom albums only ever hold photos (album-refinement-feature-spec.md) — videos never
        // get this option rather than silently no-op-ing if clicked.
        addToAlbum.setDisable(media.isVideo());
        addToAlbum.setOnAction(ev -> promptAndAddToAlbum(parent, Set.of(media.getId())));

        contextMenu.getItems()
                   .addAll(rotateCw, rotateCcw, rotate180, setRotation, new SeparatorMenuItem(),
                           setCaptureDate, new SeparatorMenuItem(), reveal, addToAlbum,
                           new SeparatorMenuItem(), deleteItem(parent, Set.of(media.getId()), context, onRemoved, "Delete..."));
        contextMenu.show(parent, e.getScreenX(), e.getScreenY());
        return contextMenu;
    }

    private @NonNull MenuItem getMenuItem(Media media, Parent parent) {
        MenuItem setRotation = new MenuItem("Set rotation...", new FontIcon("bi-bounding-box"));
        setRotation.setOnAction(ev -> MetadataEditDialogs
                .askRotationDegrees(parent.getScene()
                                          .getWindow(), media.getRotationDegrees() != null ? media.getRotationDegrees() : 0)
                .ifPresent(degrees -> Flow.begin()
                                          .bg(() -> photoRotationService.rotateAbsolute(media.getId(), Rotate.of(degrees)))
                                          .report("Could not set the rotation")));
        return setRotation;
    }

    /**
     * Shown instead of {@link #show} when the right-clicked cell is part of a larger multi-selection
     * (Ctrl/Shift+click in the grid — see {@code GridController#handleSelectionClick}). Relative
     * rotation applies the same delta to every selected media (each normalized from its own current
     * value); absolute rotation and capture date apply the same target value to all of them.
     */
    public ContextMenu showBulk(Set<Long> selection, Parent parent, ContextMenuEvent e, ViewContext context,
                                Runnable onRemoved) {
        if (selection.isEmpty()) {
            return null;
        }
        // The grid's selection changes under us as items are removed
        Set<Long>   mediaIds    = new LinkedHashSet<>(selection);
        ContextMenu contextMenu = new ContextMenu();
        int         count       = mediaIds.size();
        Set<Long>   missing     = missingMediaService.missingAmong(mediaIds);
        if (missing.size() == count) {
            contextMenu.getItems()
                       .addAll(missingItems(parent, missing, onRemoved, " (" + count + " selected)"));
            contextMenu.show(parent, e.getScreenX(), e.getScreenY());
            return contextMenu;
        }

        MenuItem rotateCw = new MenuItem("Rotate 90° (" + count + " selected)", new FontIcon(ARROW_CLOCKWISE));
        rotateCw.setOnAction(ev -> Flow.begin()
                                       .bg(() -> photoRotationService.rotateRelativeBulk(mediaIds, Rotate.ROTATE_CW))
                                       .report("Could not rotate"));

        MenuItem rotateCcw = new MenuItem("Rotate 90° CCW (" + count + " selected)", new FontIcon(ARROW_COUNTERCLOCKWISE));
        rotateCcw.setOnAction(ev -> Flow.begin()
                                        .bg(() -> photoRotationService.rotateRelativeBulk(mediaIds, Rotate.ROTATE_CCW))
                                        .report("Could not rotate"));

        MenuItem rotate180 = new MenuItem("Rotate 180° (" + count + " selected)", new FontIcon(ARROW_REPEAT));
        rotate180.setOnAction(ev -> Flow.begin()
                                        .bg(() -> photoRotationService.rotateRelativeBulk(mediaIds, Rotate.ROTATE_180))
                                        .report("Could not rotate"));

        MenuItem setRotation = getMenuItem(parent, count, mediaIds);

        MenuItem setCaptureDate = getSetCaptureDate(parent, count, mediaIds);

        contextMenu.getItems()
                   .addAll(rotateCw, rotateCcw, rotate180, setRotation, new SeparatorMenuItem(), setCaptureDate);

        // Which ids are actually photos isn't known without a DB read, and doing that read here
        // would block the FX thread while the menu opens. So this item is always enabled for a
        // non-empty selection; CustomAlbumPhotoAdditionService does the photo/video filtering
        // asynchronously and reports back via CustomAlbumVideosSkipped if anything was dropped.
        MenuItem addToAlbum = new MenuItem("Add to Album... (" + count + " selected)", new FontIcon(IMAGES));
        addToAlbum.setOnAction(ev -> promptAndAddToAlbum(parent, mediaIds));
        contextMenu.getItems()
                   .add(addToAlbum);
        contextMenu.getItems()
                   .addAll(new SeparatorMenuItem(),
                           deleteItem(parent, mediaIds, context, onRemoved, "Delete... (" + count + " selected)"));
        if (!missing.isEmpty()) {
            contextMenu.getItems()
                       .add(new SeparatorMenuItem());
            contextMenu.getItems()
                       .addAll(missingItems(parent, missing, onRemoved, " (" + missing.size() + " missing)"));
        }

        contextMenu.show(parent, e.getScreenX(), e.getScreenY());
        return contextMenu;
    }

    private MenuItem getSetCaptureDate(Parent parent, int count, Set<Long> mediaIds) {
        MenuItem setCaptureDate = new MenuItem("Set capture date... (" + count + " selected)", new FontIcon("bi-calendar-event"));
        setCaptureDate.setOnAction(ev -> MetadataEditDialogs
                .askCaptureDate(parent.getScene()
                                      .getWindow(), LocalDateTime.now())
                .ifPresent(dateTime -> Flow.begin()
                                           .bg(() -> metadataEditService.setCaptureDateBulk(mediaIds, dateTime))
                                           .report("Could not set the capture date")));
        return setCaptureDate;
    }

    private MenuItem getMenuItem(Parent parent, int count, Set<Long> mediaIds) {
        MenuItem setRotation = new MenuItem("Set rotation... (" + count + " selected)", new FontIcon("bi-bounding-box"));
        setRotation.setOnAction(ev -> MetadataEditDialogs
                .askRotationDegrees(parent.getScene()
                                          .getWindow(), 0)
                .ifPresent(degrees -> Flow.begin()
                                          .bg(() -> photoRotationService.rotateAbsoluteBulk(mediaIds, Rotate.of(degrees)))
                                          .report("Could not set the rotation")));
        return setRotation;
    }

    /**
     * "Add to Album..." for a node of the library tree: everything the node shows, or, for a pure
     * grouping node (Timeline, a person list, ...), everything below it. Videos are passed along
     * too, so {@link CustomAlbumPhotoAdditionService} reports them as skipped.
     */
    public void addTreeNodeToAlbum(Node owner, TreeItem<LibraryTreeNode> item, boolean includeSubfolders) {
        forTreeNode(item, includeSubfolders, mediaIds -> {
            if (mediaIds.isEmpty()) {
                AlertHelper.showInfo(owner, "Add to Album", "There is nothing to add here.");
            } else {
                promptAndAddToAlbum(owner, mediaIds);
            }
        });
    }

    /**
     * Collects the media of a tree node off the FX thread and hands the ids back on it.
     */
    public void forTreeNode(TreeItem<LibraryTreeNode> item, boolean includeSubfolders, Consumer<Set<Long>> action) {
        // Read the tree on the FX thread; only the DB lookups go to the background
        List<NodePayload> payloads = new ArrayList<>();
        collectPayloads(item, payloads);
        Flow.begin()
            .bg(() -> {
                Set<Long> mediaIds = new LinkedHashSet<>();
                payloads.forEach(payload -> collectMediaIds(payload, includeSubfolders, mediaIds));
                return mediaIds;
            })
            .fx(action)
            .report("Could not collect the items");
    }

    private MenuItem deleteItem(Parent parent, Set<Long> mediaIds, ViewContext context, Runnable onRemoved, String text) {
        MenuItem item = new MenuItem(text, dangerIcon("bi-trash"));
        item.setOnAction(ev -> mediaActions.delete(parent, mediaIds, context, onRemoved));
        return item;
    }

    private List<MenuItem> missingItems(Parent parent, Set<Long> mediaIds, Runnable onRemoved, String suffix) {
        MenuItem locate = new MenuItem("Locate files..." + suffix, new FontIcon("bi-search"));
        locate.setOnAction(ev -> mediaActions.locate(parent, mediaIds, onRemoved));
        MenuItem forget = new MenuItem("Delete from library" + suffix, dangerIcon("bi-eraser"));
        forget.setOnAction(ev -> mediaActions.deleteFromLibrary(parent, mediaIds, onRemoved));
        return List.of(locate, forget);
    }

    private static FontIcon dangerIcon(String literal) {
        FontIcon icon = new FontIcon(literal);
        icon.getStyleClass()
            .add("icon-danger");
        return icon;
    }

    private static void collectPayloads(TreeItem<LibraryTreeNode> item, List<NodePayload> target) {
        NodePayload payload = item.getValue()
                                  .payload();
        if (payload != null) {
            target.add(payload);
        } else {
            item.getChildren()
                .forEach(child -> collectPayloads(child, target));
        }
    }

    private void collectMediaIds(NodePayload payload, boolean includeSubfolders, Set<Long> target) {
        switch (payload) {
            case NodePayload.FolderPayload p -> collectFolder(p.folderId(), includeSubfolders, target);
            case NodePayload.TimelinePayload p -> mediaRepository.findByCaptureDate(p.year(), p.month(), p.day())
                                                                 .forEach(m -> target.add(m.getId()));
            case NodePayload.UndatedPayload p -> mediaRepository.findMediaByNullCaptureDate()
                                                                .forEach(m -> target.add(m.getId()));
            case NodePayload.AlbumPayload p -> target.addAll(albumPhotoRepository.findPhotoIdsByAlbumId(p.albumId()));
            case NodePayload.PersonPayload p -> faceRepository.findByPersonId(p.personId())
                                                              .forEach(face -> target.add(face.getMediaId()));
            case NodePayload.CustomAlbumPayload p -> customAlbumPhotoRepository.findByAlbumId(p.customAlbumId())
                                                                               .forEach(r -> target.add(r.getPhotoId()));
        }
    }

    private void collectFolder(long folderId, boolean includeSubfolders, Set<Long> target) {
        mediaRepository.findMediaByFolderId(folderId)
                       .forEach(media -> target.add(media.getId()));
        if (includeSubfolders) {
            folderRepository.findChildren(folderId)
                            .forEach(child -> collectFolder(child.getId(), true, target));
        }
    }

    private void rotateCurrentPhoto(Media media, Rotate deltaDegrees) {
        Flow.begin()
            .bg(() -> photoRotationService.rotateAndClearAiResults(media.getId(), deltaDegrees))
            .report("Could not rotate");
    }

    /**
     * Shared by {@link #show} and {@link #showBulk}: loads the existing custom albums (off the FX
     * thread — this is a DB read triggered by a menu click, not menu construction), shows
     * {@link AlbumPickerDialog} on the FX thread, then performs the actual add (existing album) or
     * create-and-add (new album) back off the FX thread.
     */
    private void promptAndAddToAlbum(Node parent, Set<Long> mediaIds) {
        Flow.begin()
            .bg(() -> customAlbumRepository.findAll()
                                           .stream()
                                           .map(a -> new AlbumPickerDialog.AlbumChoice(a.getId(), a.getName()))
                                           .toList())
            .fx(choices -> AlbumPickerDialog.ask(parent.getScene()
                                                       .getWindow(), choices)
                                            .ifPresent(result -> Flow.begin()
                                                                     .bg(() -> {
                                                                         switch (result) {
                                                                             case AlbumPickerDialog.Result.Existing(
                                                                                     long albumId
                                                                             ) ->
                                                                                     customAlbumPhotoAdditionService.addPhotos(albumId, mediaIds);
                                                                             case AlbumPickerDialog.Result.New(
                                                                                     String name
                                                                             ) ->
                                                                                     customAlbumPhotoAdditionService.createAlbumAndAddPhotos(name, mediaIds);
                                                                         }
                                                                     })
                                                                     .report("Could not add to the album")))
            .report("Could not list the albums");
    }
}

