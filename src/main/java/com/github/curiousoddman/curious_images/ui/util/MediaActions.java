package com.github.curiousoddman.curious_images.ui.util;

import com.github.curiousoddman.curious_images.domain.library.AlbumRemovalService;
import com.github.curiousoddman.curious_images.domain.library.FolderTree;
import com.github.curiousoddman.curious_images.domain.library.LocateMissingService;
import com.github.curiousoddman.curious_images.domain.library.MediaDeletionService;
import com.github.curiousoddman.curious_images.domain.library.MediaFile;
import com.github.curiousoddman.curious_images.domain.library.MissingMediaService;
import com.github.curiousoddman.curious_images.event.model.MediaRemovedEvent;
import com.github.curiousoddman.curious_images.event.model.TreeViewUpdateEvent;
import com.github.curiousoddman.curious_images.event.payload.TreeViewUpdatePayload;
import com.github.curiousoddman.curious_images.model.ViewContext;
import com.github.curiousoddman.curious_images.persistence.CustomAlbumRepository;
import com.github.curiousoddman.curious_images.persistence.LibraryFileRepository;
import com.github.curiousoddman.curious_images.util.async.Flow;
import com.github.curiousoddman.curious_images.util.async.jobs.JobManager;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.layout.Region;
import javafx.stage.DirectoryChooser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static com.github.curiousoddman.curious_images.util.HumanReadableUtils.size;

/**
 * The user-facing side of deleting, locating and forgetting media: every confirmation dialog is
 * here. All methods are called on the FX thread.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MediaActions {
    private static final int SHOWN_PATHS = 5;

    private final MediaDeletionService      deletionService;
    private final LocateMissingService      locateService;
    private final AlbumRemovalService       albumRemovalService;
    private final MissingMediaService       missingService;
    private final LibraryFileRepository     fileRepository;
    private final FolderTree                folderTree;
    private final CustomAlbumRepository     customAlbumRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final JobManager                jobManager;

    /**
     * Delete a selection. Inside an album or person page the user chooses between taking the
     * items out of it and deleting the files.
     *
     * @param onRemoved run on the FX thread if anything was removed, may be {@code null}
     */
    public void delete(Node owner, Set<Long> mediaIds, ViewContext context, Runnable onRemoved) {
        if (mediaIds.isEmpty()) {
            return;
        }
        Set<Long> ids = Set.copyOf(mediaIds);
        if (context != null) {
            String     place     = context instanceof ViewContext.Person ? "person" : "album";
            ButtonType fromAlbum = new ButtonType("Remove from this " + place);
            ButtonType fromDisk  = new ButtonType("Delete files...");
            ButtonType answer = ask(owner, Alert.AlertType.CONFIRMATION, "Delete",
                    "Remove " + items(ids.size()) + " from this " + place + ", or delete the files?",
                    "Removing from the " + place + " keeps the files and keeps them in your library.",
                    fromAlbum, fromDisk).orElse(ButtonType.CANCEL);
            if (answer == fromAlbum) {
                Flow.begin()
                    .bg(() -> {
                        albumRemovalService.remove(context, ids);
                        eventPublisher.publishEvent(new MediaRemovedEvent(this, ids, context));
                    })
                    .fx(() -> run(onRemoved))
                    .report("Could not remove the items");
                return;
            }
            if (answer != fromDisk) {
                return;
            }
        }
        Flow.begin()
            .bg(() -> deletionService.plan(ids))
            .fx(plan -> confirmAndDelete(owner, plan, onRemoved))
            .report("Could not prepare the deletion");
    }

    public void deleteFolder(Node owner, long folderId) {
        Flow.begin()
            .bg(() -> deletionService.planFolder(folderId))
            .fx(plan -> confirmAndDelete(owner, plan, null))
            .report("Could not prepare the folder deletion");
    }

    private void confirmAndDelete(Node owner, MediaDeletionService.Plan plan, Runnable onRemoved) {
        if (plan.count() == 0) {
            AlertHelper.showInfo(owner, "Delete", "There are no photos or videos to delete here.");
            return;
        }
        int onDisk = plan.recyclable()
                         .size() + plan.unrecyclable()
                                       .size();
        StringBuilder text = new StringBuilder();
        text.append("Items: ")
            .append(plan.count())
            .append("\nSize: ")
            .append(size(plan.bytes()))
            .append("\nLocation: ")
            .append(location(plan.folder(), plan.directories()));
        if (!plan.recyclable()
                 .isEmpty()) {
            text.append("\n\n")
                .append(items(plan.recyclable()
                                  .size()))
                .append(" will be moved to the Recycle Bin.");
        }
        if (!plan.unrecyclable()
                 .isEmpty()) {
            text.append("\n\n")
                .append(items(plan.unrecyclable()
                                  .size()))
                .append(" without a Recycle Bin on the drive. You will be asked separately.");
        }
        if (!plan.gone()
                 .isEmpty()) {
            text.append("\n\n")
                .append(items(plan.gone()
                                  .size()))
                .append(" already gone from disk, to be removed from the library only.");
        }
        if (plan.folder() != null) {
            text.append("""
                    
                    
                    Only photos and videos known to the library are deleted. Folders are removed only if \
                    nothing is left in them.""");
        }
        ButtonType go = new ButtonType("Delete", ButtonBar.ButtonData.OK_DONE);
        if (ask(owner, Alert.AlertType.CONFIRMATION, "Delete", "Delete " + items(plan.count()) + "?", text.toString(), go)
                .orElse(ButtonType.CANCEL) != go) {
            return;
        }

        boolean permanently = false;
        if (!plan.unrecyclable()
                 .isEmpty()) {
            ButtonType forGood = new ButtonType("Delete permanently", ButtonBar.ButtonData.OK_DONE);
            ButtonType keep    = new ButtonType("Keep these files", ButtonBar.ButtonData.CANCEL_CLOSE);
            ButtonType answer = ask(owner, Alert.AlertType.WARNING, "Permanent delete",
                    "PERMANENTLY delete " + items(plan.unrecyclable()
                                                      .size()) + "?",
                    "Size: " + size(MediaDeletionService.bytes(plan.unrecyclable()))
                            + "\nLocation: " + location(plan.folder(), new MediaDeletionService.Plan(
                            plan.unrecyclable(), List.of(), List.of(), null).directories())
                            + "\n\nThis drive has no Recycle Bin. These files CANNOT be restored.",
                    forGood, keep).orElse(keep);
            permanently = answer == forGood;
            if (!permanently && onDisk == plan.unrecyclable()
                                              .size() && plan.gone()
                                                             .isEmpty()) {
                return;
            }
        }

        boolean agreed = permanently;
        Flow.begin()
            .bg(() -> {
                MediaDeletionService.Outcome outcome = deletionService.delete(plan, agreed);
                eventPublisher.publishEvent(new MediaRemovedEvent(this, outcome.removedIds(), null));
                return outcome;
            })
            .fx(outcome -> {
                if (!outcome.removedIds()
                            .isEmpty()) {
                    run(onRemoved);
                }
                if (!outcome.failures()
                            .isEmpty()) {
                    AlertHelper.showWarning(owner, "Delete",
                            items(outcome.failures()
                                         .size()) + " could not be deleted:\n\n" + firstLines(outcome.failures()));
                }
            })
            .onError(e -> {
                log.error("Deleting failed", e);
                AlertHelper.showError(owner, "Delete", "Failed: " + e.getMessage());
            });
    }

    /**
     * "Delete from library": forgets entries whose files are gone.
     */
    public void deleteFromLibrary(Node owner, Set<Long> mediaIds, Runnable onRemoved) {
        Set<Long> ids = missingService.missingAmong(mediaIds);
        if (ids.isEmpty()) {
            return;
        }
        Flow.begin()
            .bg(() -> fileRepository.findByIds(ids))
            .fx(files -> {
                String text = "Items: " + files.size()
                        + "\nSize: " + size(MediaDeletionService.bytes(files))
                        + "\nLocation: " + location(null, new MediaDeletionService.Plan(
                        List.of(), List.of(), files, null).directories())
                        + "\n\nThese files are no longer on disk. Their album memberships, tags, faces and "
                        + "thumbnails are removed. This cannot be undone.";
                ButtonType go = new ButtonType("Delete from library", ButtonBar.ButtonData.OK_DONE);
                if (ask(owner, Alert.AlertType.CONFIRMATION, "Delete from library",
                        "Delete " + items(files.size()) + " from the library?", text, go).orElse(ButtonType.CANCEL) != go) {
                    return;
                }
                Flow.begin()
                    .bg(() -> {
                        MediaDeletionService.Outcome outcome = deletionService.forgetMissing(ids);
                        eventPublisher.publishEvent(new MediaRemovedEvent(this, outcome.removedIds(), null));
                    })
                    .fx(() -> run(onRemoved))
                    .report("Could not delete from the library");
            })
            .report("Could not delete from the library");
    }

    public void locate(Node owner, Set<Long> mediaIds, Runnable onFound) {
        Set<Long> ids = missingService.missingAmong(mediaIds);
        if (ids.isEmpty()) {
            return;
        }
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle("Choose a folder to search for " + items(ids.size()));
        File directory = chooser.showDialog(owner.getScene()
                                                 .getWindow());
        if (directory == null) {
            return;
        }
        boolean accepted = jobManager.submitLocateFilesJob(ids, directory.toPath(),
                                             outcome -> Platform.runLater(() -> showLocated(owner, outcome, onFound)),
                                             e -> Platform.runLater(() -> AlertHelper.showError(owner,
                                                     "Locate files", "Failed: " + e.getMessage())))
                                     .isPresent();
        if (!accepted) {
            AlertHelper.showInfo(owner, "Locate files",
                    "A search for files is already running or waiting. Start this one when it has finished.");
        }
    }

    private void showLocated(Node owner, LocateMissingService.Outcome outcome, Runnable onFound) {
        StringBuilder text = new StringBuilder("Found " + outcome.found() + " of " + outcome.searched() + ".");
        if (outcome.byNameOnly() > 0) {
            text.append("\n\n")
                .append(outcome.byNameOnly())
                .append(" had no fingerprint and were matched by file name and size.");
        }
        if (outcome.merged() > 0) {
            text.append("\n\n")
                .append(outcome.merged())
                .append(" were already in the library at their new place. The newer entry was kept and "
                        + "album memberships and manual face assignments were moved to it.");
        }
        if (outcome.addedFolder() != null) {
            text.append("\n\nThis folder was added to your library:\n")
                .append(outcome.addedFolder())
                .append("\nIt holds only the located files. A rescan checks them but imports nothing else "
                        + "from this folder.");
        }
        AlertHelper.showInfo(owner, "Locate files", text.toString());
        if (outcome.found() > 0) {
            run(onFound);
        }
    }

    /**
     * Delete or locate for everything missing below a folder.
     */
    public void forFolder(long folderId, java.util.function.Consumer<Set<Long>> action) {
        Flow.begin()
            .bg(() -> {
                Set<Long> ids = new java.util.LinkedHashSet<>();
                fileRepository.findByFolderIds(folderTree.load()
                                                         .subtree(folderId))
                              .stream()
                              .map(MediaFile::id)
                              .filter(missingService::isMissing)
                              .forEach(ids::add);
                return ids;
            })
            .fx(action)
            .report("Could not list the missing files");
    }

    public void deleteAlbum(Node owner, long albumId, String name) {
        ButtonType go = new ButtonType("Delete album", ButtonBar.ButtonData.OK_DONE);
        if (ask(owner, Alert.AlertType.CONFIRMATION, "Delete album", "Delete album \"" + name + "\"?",
                "The album and its Yes/No marks will be removed. This cannot be undone. Your photos stay in the library.",
                go).orElse(ButtonType.CANCEL) != go) {
            return;
        }
        Flow.begin()
            .bg(() -> {
                customAlbumRepository.delete(albumId);
                eventPublisher.publishEvent(new TreeViewUpdateEvent(this,
                        new TreeViewUpdatePayload.CustomAlbumDelete(albumId)));
            })
            .report("Could not delete the album");
    }

    /**
     * A dialog whose default button (Enter) is Cancel, so nothing is deleted by reflex.
     */
    private static Optional<ButtonType> ask(Node owner, Alert.AlertType type, String title, String header,
                                            String content, ButtonType... choices) {
        List<ButtonType> buttons = new ArrayList<>(List.of(choices));
        if (buttons.stream()
                   .noneMatch(b -> b.getButtonData()
                                    .isCancelButton())) {
            buttons.add(ButtonType.CANCEL);
        }
        Alert alert = new Alert(type, content, buttons.toArray(new ButtonType[0]));
        alert.setTitle(title);
        alert.setHeaderText(header);
        alert.getDialogPane()
             .setMinWidth(480);
        // Without this the explanation gets cut off with "..."
        alert.getDialogPane()
             .setMinHeight(Region.USE_PREF_SIZE);
        for (ButtonType button : buttons) {
            ((Button) alert.getDialogPane()
                           .lookupButton(button)).setDefaultButton(button.getButtonData()
                                                                         .isCancelButton());
        }
        if (owner != null && owner.getScene() != null) {
            alert.initOwner(owner.getScene()
                                 .getWindow());
        }
        return alert.showAndWait();
    }

    private static String location(Path folder, Set<Path> directories) {
        if (folder != null) {
            return folder.toString();
        }
        List<String> paths = directories.stream()
                                        .map(String::valueOf)
                                        .sorted()
                                        .toList();
        return paths.size() == 1
                ? paths.getFirst()
                : "\n" + firstLines(paths);
    }

    private static String firstLines(List<String> lines) {
        String text = String.join("\n", lines.subList(0, Math.min(SHOWN_PATHS, lines.size())));
        return lines.size() > SHOWN_PATHS ? text + "\n... and " + (lines.size() - SHOWN_PATHS) + " more" : text;
    }

    private static String items(int count) {
        return count + (count == 1 ? " item" : " items");
    }

    private static void run(Runnable runnable) {
        if (runnable != null) {
            runnable.run();
        }
    }
}
