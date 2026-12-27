package com.github.curiousoddman.curious_images.ui.nodes;

import javafx.scene.control.TreeItem;

/**
 * What the library tree's context menu can do with a node.
 */
public interface TreeActions {
    boolean isMissing(TreeItem<LibraryTreeNode> item);

    void addToAlbum(TreeItem<LibraryTreeNode> item, boolean includeSubfolders);

    /**
     * Delete key and "Delete...": files for folders and timeline nodes, the album for custom albums.
     */
    void delete(TreeItem<LibraryTreeNode> item);

    void locate(TreeItem<LibraryTreeNode> item);
}
