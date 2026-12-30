package com.github.curiousoddman.curious_images.ui.controller.services;

import com.github.curiousoddman.curious_images.event.model.MediaRemovedEvent;
import com.github.curiousoddman.curious_images.event.model.MissingStateChangedEvent;
import com.github.curiousoddman.curious_images.event.model.ThumbnailsReadyEvent;
import com.github.curiousoddman.curious_images.model.UiElement;
import com.github.curiousoddman.curious_images.model.bundle.GridCellResources;
import com.github.curiousoddman.curious_images.ui.FxmlLoader;
import com.github.curiousoddman.curious_images.ui.FxmlView;
import com.github.curiousoddman.curious_images.ui.controller.custom.GridController;
import com.github.curiousoddman.curious_images.ui.controller.screen.CustomAlbumController;
import com.github.curiousoddman.curious_images.ui.controller.screen.DuplicatesController;
import com.github.curiousoddman.curious_images.ui.controller.screen.FolderDuplicatesController;
import com.github.curiousoddman.curious_images.ui.controller.screen.ImportStatsController;
import com.github.curiousoddman.curious_images.ui.controller.screen.PersonDetailController;
import javafx.scene.Node;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static com.github.curiousoddman.curious_images.ui.util.UiUtils.fxManage;
import static com.github.curiousoddman.curious_images.ui.util.UiUtils.fxUnmanage;
import static com.sun.javafx.util.Utils.runOnFxThread;

@Slf4j
@Component
@RequiredArgsConstructor
public class LibraryViewManager {
    private final FxmlLoader fxmlLoader;

    private final List<UiElement<?>> uiElements = new ArrayList<>();

    private UiElement<GridController>             photoGrid;
    private UiElement<DuplicatesController>       duplicates;
    private UiElement<FolderDuplicatesController> folderDuplicates;
    private UiElement<PersonDetailController>     personDetails;
    private UiElement<ImportStatsController>      importStats;
    private UiElement<CustomAlbumController>      customAlbum;
    private int                                   customAlbumIndex;

    public void initialize(UiElement<GridController> photoGridView,
                           UiElement<DuplicatesController> duplicatesContainer,
                           UiElement<FolderDuplicatesController> folderDuplicatesContainer,
                           UiElement<PersonDetailController> personDetailContainer,
                           UiElement<ImportStatsController> importStatsContainer,
                           UiElement<CustomAlbumController> customAlbumContainer) {
        this.photoGrid = photoGridView;
        this.duplicates = duplicatesContainer;
        this.folderDuplicates = folderDuplicatesContainer;
        this.personDetails = personDetailContainer;
        this.importStats = importStatsContainer;
        this.customAlbum = customAlbumContainer;

        uiElements.add(photoGridView);
        uiElements.add(personDetailContainer);
        uiElements.add(duplicatesContainer);
        uiElements.add(folderDuplicatesContainer);
        uiElements.add(importStatsContainer);
        customAlbumIndex = uiElements.size();
        uiElements.add(customAlbumContainer);
    }

    public PersonDetailController showPersonDetail(long personId, UiElement<PersonDetailController> personDetailsElement, GridCellResources gridCellResources) {
        PersonDetailController controller = personDetailsElement.controller();
        if (personDetailsElement.controller() == null) {
            controller = fxmlLoader.loadFxmlAndAttachToParent(personDetails.pane(), FxmlView.PERSON_DETAIL, gridCellResources)
                                   .controller();

            if (uiElements.get(1)
                          .controller() != null) {
                // This should only be called once when the controller for person details does not exist yet
                throw new IllegalStateException("oops, something went wrong");
            }
            UiElement<PersonDetailController> element = new UiElement<>(personDetailsElement.pane(), controller);
            personDetailsElement = element;
            uiElements.set(1, element);
        }

        show(personDetailsElement);
        controller.loadPerson(personId);
        return controller;
    }

    public void showPhotoGrid() {
        show(photoGrid);
    }

    public CustomAlbumController showCustomAlbum(long customAlbumId, UiElement<CustomAlbumController> customAlbumElement, GridCellResources gridCellResources) {
        CustomAlbumController controller = customAlbumElement.controller();
        if (controller == null) {
            controller = fxmlLoader.loadFxmlAndAttachToParent(customAlbum.pane(), FxmlView.CUSTOM_ALBUM, gridCellResources)
                                   .controller();

            if (uiElements.get(customAlbumIndex)
                          .controller() != null) {
                throw new IllegalStateException("oops, something went wrong");
            }
            UiElement<CustomAlbumController> element = new UiElement<>(customAlbumElement.pane(), controller);
            customAlbumElement = element;
            uiElements.set(customAlbumIndex, element);
        }

        show(customAlbumElement);
        controller.loadAlbum(customAlbumId);
        return controller;
    }

    public void showDuplicatesView() {
        show(duplicates);
        duplicates.controller()
                  .activateDuplicatesView();
    }

    public void showFolderDuplicatesView() {
        show(folderDuplicates);
        folderDuplicates.controller()
                        .activateFolderDuplicatesView();
    }

    public void showImportStats() {
        show(importStats);
        importStats.controller()
                   .refresh();
    }

    @EventListener
    public void onThumbnailReady(ThumbnailsReadyEvent event) {
        for (UiElement<?> iter : uiElements) {
            if (iter.controller() instanceof ThumbnailReadyEventListener listener) {
                if (iter.pane()
                        .isVisible()) {
                    listener.onThumbnailReady(event);
                }
            }
        }
    }

    // Hidden views hear about these too, so that they are not stale when shown again
    @EventListener
    public void onMediaRemoved(MediaRemovedEvent event) {
        forEachContentListener(listener -> listener.onMediaRemoved(event));
    }

    @EventListener
    public void onMissingStateChanged(MissingStateChangedEvent event) {
        forEachContentListener(LibraryContentListener::onMissingStateChanged);
    }

    private void forEachContentListener(Consumer<LibraryContentListener> action) {
        runOnFxThread(() -> {
            for (UiElement<?> element : uiElements) {
                if (element.controller() instanceof LibraryContentListener listener) {
                    action.accept(listener);
                }
            }
        });
    }

    private void show(UiElement<?> uiElement) {
        Node toShow = null;
        for (UiElement<?> iter : uiElements) {
            Node parent = iter.pane();
            if (parent == uiElement.pane()) {
                toShow = parent;
            } else {
                fxUnmanage(parent);
                parent.setVisible(false);
                parent.setManaged(false);
            }
        }

        if (toShow != null) {
            fxManage(toShow);
        } else {
            log.error("Nothing to show !!!! {}", uiElement);
        }
    }
}
