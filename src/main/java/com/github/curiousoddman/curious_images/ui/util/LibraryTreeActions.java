package com.github.curiousoddman.curious_images.ui.util;

import com.github.curiousoddman.curious_images.domain.library.MissingMediaService;
import com.github.curiousoddman.curious_images.ui.nodes.LibraryTreeNode;
import com.github.curiousoddman.curious_images.ui.nodes.NodePayload;
import com.github.curiousoddman.curious_images.ui.nodes.TreeActions;
import javafx.scene.Node;
import javafx.scene.control.TreeItem;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class LibraryTreeActions {
    private final GridContextMenu     gridContextMenu;
    private final MediaActions        mediaActions;
    private final MissingMediaService missingMediaService;

    public TreeActions forTree(Node owner) {
        return new TreeActions() {
            @Override
            public boolean isMissing(TreeItem<LibraryTreeNode> item) {
                return item.getValue()
                           .payload() instanceof NodePayload.FolderPayload(long folderId)
                        && missingMediaService.isFolderMissing(folderId);
            }

            @Override
            public void addToAlbum(TreeItem<LibraryTreeNode> item, boolean includeSubfolders) {
                gridContextMenu.addTreeNodeToAlbum(owner, item, includeSubfolders);
            }

            @Override
            public void delete(TreeItem<LibraryTreeNode> item) {
                LibraryTreeNode node = item.getValue();
                switch (node.payload()) {
                    case NodePayload.FolderPayload(long folderId) -> {
                        if (isMissing(item)) {
                            mediaActions.forFolder(folderId, ids -> mediaActions.deleteFromLibrary(owner, ids, null));
                        } else {
                            mediaActions.deleteFolder(owner, folderId);
                        }
                    }
                    case NodePayload.TimelinePayload ignored -> deleteShown(item);
                    case NodePayload.UndatedPayload ignored -> deleteShown(item);
                    case NodePayload.CustomAlbumPayload(long albumId) ->
                            mediaActions.deleteAlbum(owner, albumId, node.displayName());
                    case null, default -> {
                        // Grouping nodes, AI albums and people have no delete of their own
                    }
                }
            }

            @Override
            public void locate(TreeItem<LibraryTreeNode> item) {
                if (item.getValue()
                        .payload() instanceof NodePayload.FolderPayload(long folderId)) {
                    mediaActions.forFolder(folderId, ids -> mediaActions.locate(owner, ids, null));
                }
            }

            private void deleteShown(TreeItem<LibraryTreeNode> item) {
                gridContextMenu.forTreeNode(item, true, ids -> mediaActions.delete(owner, ids, null, null));
            }
        };
    }
}
