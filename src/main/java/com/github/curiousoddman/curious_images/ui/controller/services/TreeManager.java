package com.github.curiousoddman.curious_images.ui.controller.services;

import com.github.curiousoddman.curious_images.dbobj.tables.records.AlbumRecord;
import com.github.curiousoddman.curious_images.dbobj.tables.records.CustomAlbumRecord;
import com.github.curiousoddman.curious_images.dbobj.tables.records.FolderRecord;
import com.github.curiousoddman.curious_images.dbobj.tables.records.ImportRootRecord;
import com.github.curiousoddman.curious_images.dbobj.tables.records.PersonRecord;
import com.github.curiousoddman.curious_images.event.model.AiPipelineCompleteEvent;
import com.github.curiousoddman.curious_images.event.model.ImportStatsUpdatedEvent;
import com.github.curiousoddman.curious_images.event.model.LibraryUpdatedEvent;
import com.github.curiousoddman.curious_images.event.model.MediaRemovedEvent;
import com.github.curiousoddman.curious_images.event.model.MissingStateChangedEvent;
import com.github.curiousoddman.curious_images.event.model.TreeViewUpdateEvent;
import com.github.curiousoddman.curious_images.event.payload.TreeViewUpdatePayload;
import com.github.curiousoddman.curious_images.model.ImportJobStats;
import com.github.curiousoddman.curious_images.model.TimelineData;
import com.github.curiousoddman.curious_images.persistence.AlbumRepository;
import com.github.curiousoddman.curious_images.persistence.CustomAlbumRepository;
import com.github.curiousoddman.curious_images.persistence.FolderRepository;
import com.github.curiousoddman.curious_images.persistence.ImportJobStatsRepository;
import com.github.curiousoddman.curious_images.persistence.ImportRootRepository;
import com.github.curiousoddman.curious_images.persistence.MediaRepository;
import com.github.curiousoddman.curious_images.persistence.PersonRepository;
import com.github.curiousoddman.curious_images.ui.nodes.LibraryTreeNode;
import com.github.curiousoddman.curious_images.ui.nodes.NodePayload;
import com.github.curiousoddman.curious_images.util.async.Flow;
import javafx.collections.ObservableList;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Month;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static com.sun.javafx.util.Utils.runOnFxThread;

@Slf4j
@Component
@RequiredArgsConstructor
public class TreeManager {
    private static final List<AlbumTypeGroup> ALBUM_TYPE_GROUPS = List.of(
            new AlbumTypeGroup("EVENT", "Event", LibraryTreeNode.NodeType.ALBUM_EVENT_ROOT, LibraryTreeNode.NodeType.ALBUM_EVENT),
            new AlbumTypeGroup("LOCATION", "Location", LibraryTreeNode.NodeType.ALBUM_LOCATION_ROOT, LibraryTreeNode.NodeType.ALBUM_LOCATION),
            new AlbumTypeGroup("SIMILARITY", "Similarity", LibraryTreeNode.NodeType.ALBUM_SIMILARITY_ROOT, LibraryTreeNode.NodeType.ALBUM_SIMILARITY));

    private final ImportRootRepository     importRootRepository;
    private final FolderRepository         folderRepository;
    private final MediaRepository          mediaRepository;
    private final AlbumRepository          albumRepository;
    private final CustomAlbumRepository    customAlbumRepository;
    private final PersonRepository         personRepository;
    private final ImportJobStatsRepository importJobStatsRepository;

    private TreeView<LibraryTreeNode> libraryTreeView;
    private boolean                   keepingView;

    /**
     * True while a rebuild re-selects the node whose view is already up to date.
     */
    public boolean isKeepingView() {
        return keepingView;
    }

    public void initialize(TreeView<LibraryTreeNode> libraryTreeView) {
        this.libraryTreeView = libraryTreeView;
    }

    public List<TreeItem<LibraryTreeNode>> buildImportRootItems() {
        List<TreeItem<LibraryTreeNode>> rootItems = new ArrayList<>();
        for (ImportRootRecord importRoot : importRootRepository.findAll()) {
            FolderRecord rootFolder = folderRepository.findRootFolder(importRoot.getId())
                                                      .orElse(null);
            Long        rootFolderId = rootFolder == null ? null : rootFolder.getId();
            NodePayload payload      = rootFolderId == null ? null : new NodePayload.FolderPayload(rootFolderId);
            TreeItem<LibraryTreeNode> folderRootItem = new TreeItem<>(
                    new LibraryTreeNode(importRoot.getPath(), payload, LibraryTreeNode.NodeType.IMPORT_ROOT));
            if (rootFolderId != null) {
                folderRootItem.getChildren()
                              .addAll(buildFolderItems(rootFolderId));
            }
            rootItems.add(folderRootItem);
        }
        return rootItems;
    }

    /**
     * The "Last Import" node — sibling of the IMPORT_ROOT entries built above, but always present
     * (even before any import has ever run) and payload-less like DUPLICATES_FILE_ROOT: selecting
     * it shows the Last Import stats view (see {@code LibraryController#onTreeSelectionChanged}
     * and {@code ImportStatsController}), it doesn't drill into anything itself.
     */
    public TreeItem<LibraryTreeNode> buildImportStatsItem() {
        String label = importStatsLabel(importJobStatsRepository.findLast()
                                                                .orElse(null));
        return new TreeItem<>(new LibraryTreeNode(label, null, LibraryTreeNode.NodeType.IMPORT_STATS));
    }

    private String importStatsLabel(ImportJobStats stats) {
        if (stats == null) {
            return "Last Import";
        }
        String suffix = stats.status()
                             .asText();
        return "Last Import (" + suffix + ")";
    }

    public List<TreeItem<LibraryTreeNode>> buildTimelineItems() {
        TimelineData data = mediaRepository.findTimelineData();

        Map<Integer, Map<Integer, List<TimelineData.TimelineDay>>> byYearMonth = new LinkedHashMap<>();
        for (TimelineData.TimelineDay day : data.days()) {
            byYearMonth.computeIfAbsent(day.year(), y -> new LinkedHashMap<>())
                       .computeIfAbsent(day.month(), m -> new ArrayList<>())
                       .add(day);
        }

        List<TreeItem<LibraryTreeNode>> items = new ArrayList<>();

        for (var yearEntry : byYearMonth.entrySet()) {
            int year = yearEntry.getKey();
            int yearCount = yearEntry.getValue()
                                     .values()
                                     .stream()
                                     .flatMap(List::stream)
                                     .mapToInt(TimelineData.TimelineDay::count)
                                     .sum();

            TreeItem<LibraryTreeNode> yearItem = new TreeItem<>(new LibraryTreeNode(
                    year + " (" + yearCount + ")",
                    new NodePayload.TimelinePayload(year, null, null),
                    LibraryTreeNode.NodeType.TIMELINE_YEAR));

            for (var monthEntry : yearEntry.getValue()
                                           .entrySet()) {
                int month = monthEntry.getKey();
                int monthCount = monthEntry.getValue()
                                           .stream()
                                           .mapToInt(TimelineData.TimelineDay::count)
                                           .sum();
                String monthName = Month.of(month)
                                        .getDisplayName(TextStyle.FULL, Locale.getDefault());

                TreeItem<LibraryTreeNode> monthItem = new TreeItem<>(new LibraryTreeNode(
                        monthName + " (" + monthCount + ")",
                        new NodePayload.TimelinePayload(year, month, null),
                        LibraryTreeNode.NodeType.TIMELINE_MONTH));

                for (TimelineData.TimelineDay day : monthEntry.getValue()) {
                    monthItem.getChildren()
                             .add(new TreeItem<>(new LibraryTreeNode(
                                     day.day() + " (" + day.count() + ")",
                                     new NodePayload.TimelinePayload(year, month, day.day()),
                                     LibraryTreeNode.NodeType.TIMELINE_DAY)));
                }
                yearItem.getChildren()
                        .add(monthItem);
            }
            items.add(yearItem);
        }

        if (data.undatedCount() > 0) {
            items.add(new TreeItem<>(new LibraryTreeNode(
                    "Undated (" + data.undatedCount() + ")",
                    new NodePayload.UndatedPayload(),
                    LibraryTreeNode.NodeType.TIMELINE_UNDATED)));
        }
        return items;
    }

    public List<TreeItem<LibraryTreeNode>> buildAlbumItems() {
        Map<String, List<AlbumRecord>> byType = new LinkedHashMap<>();
        for (AlbumRecord album : albumRepository.findAll()) {
            byType.computeIfAbsent(album.getType(), k -> new ArrayList<>())
                  .add(album);
        }

        List<TreeItem<LibraryTreeNode>> items = new ArrayList<>();
        for (AlbumTypeGroup group : ALBUM_TYPE_GROUPS) {
            List<AlbumRecord> albums = byType.getOrDefault(group.albumType(), List.of());

            TreeItem<LibraryTreeNode> groupRoot = new TreeItem<>(
                    new LibraryTreeNode(group.label(), null, group.rootType()));
            List<TreeItem<LibraryTreeNode>> children = new ArrayList<>();
            for (AlbumRecord album : albums) {
                children.add(new TreeItem<>(new LibraryTreeNode(
                        album.getName(), new NodePayload.AlbumPayload(album.getId()), group.leafType())));
            }
            groupRoot.getChildren()
                     .setAll(children);
            groupRoot.setExpanded(false);

            items.add(groupRoot);
        }
        items.add(buildCustomAlbumGroup());
        return items;
    }

    /**
     * "Custom" group root under Albums — user-created albums (album-refinement-feature-spec.md),
     * backed by {@code custom_album} rather than {@code album}. Built separately from the
     * {@link #ALBUM_TYPE_GROUPS} loop above since it reads a different repository/table
     * entirely, not just a different {@code type} value of the same one.
     */
    private TreeItem<LibraryTreeNode> buildCustomAlbumGroup() {
        TreeItem<LibraryTreeNode> groupRoot = new TreeItem<>(
                new LibraryTreeNode("Custom", null, LibraryTreeNode.NodeType.ALBUM_CUSTOM_ROOT));
        List<TreeItem<LibraryTreeNode>> children = new ArrayList<>();
        for (CustomAlbumRecord album : customAlbumRepository.findAll()) {
            children.add(new TreeItem<>(new LibraryTreeNode(
                    album.getName(), new NodePayload.CustomAlbumPayload(album.getId()),
                    LibraryTreeNode.NodeType.ALBUM_CUSTOM)));
        }
        groupRoot.getChildren()
                 .setAll(children);
        groupRoot.setExpanded(false);
        return groupRoot;
    }

    public List<TreeItem<LibraryTreeNode>> buildPersonItems() {
        List<TreeItem<LibraryTreeNode>> items = new ArrayList<>();
        for (PersonRecord person : personRepository.findAll()) {
            String label = person.getName() != null ? person.getName() : "Person #" + person.getId();
            items.add(new TreeItem<>(new LibraryTreeNode(
                    label, new NodePayload.PersonPayload(person.getId()), LibraryTreeNode.NodeType.PERSON)));
        }
        return items;
    }

    @SneakyThrows
    @EventListener
    public void onLibraryDataUpdated(LibraryUpdatedEvent event) {
        rebuild(true);
    }

    @EventListener
    public void onMediaRemoved(MediaRemovedEvent event) {
        if (event.getFrom() == null) {
            rebuild(false); // counts changed and folders may be gone; the views update themselves
        }
    }

    @EventListener
    public void onMissingStateChanged(MissingStateChangedEvent event) {
        runOnFxThread(() -> libraryTreeView.refresh());
    }

    private void rebuild(boolean reloadView) {
        log.info("Rebuilding library tree");
        Flow.begin()
            .bg(() -> new BuiltTreeSections(
                    buildImportRootItems(), buildTimelineItems(), buildAlbumItems(), buildPersonItems()))
            .fx(built -> {
                TreeItem<LibraryTreeNode> foldersRoot = new TreeItem<>(
                        new LibraryTreeNode("Folders", null, LibraryTreeNode.NodeType.FOLDERS_ROOT));
                foldersRoot.getChildren()
                           .setAll(built.folderItems());
                foldersRoot.getChildren()
                           .add(buildImportStatsItem());
                foldersRoot.setExpanded(true);

                TreeItem<LibraryTreeNode> timelineRoot = new TreeItem<>(
                        new LibraryTreeNode("Timeline", null, LibraryTreeNode.NodeType.TIMELINE_ROOT));
                timelineRoot.getChildren()
                            .setAll(built.timelineItems());
                timelineRoot.setExpanded(false);

                TreeItem<LibraryTreeNode> albumsRoot = new TreeItem<>(
                        new LibraryTreeNode("Albums", null, LibraryTreeNode.NodeType.ALBUMS_ROOT));
                albumsRoot.getChildren()
                          .setAll(built.albumItems());
                albumsRoot.setExpanded(false);

                TreeItem<LibraryTreeNode> personsRoot = new TreeItem<>(
                        new LibraryTreeNode("People", null, LibraryTreeNode.NodeType.PERSONS_ROOT));
                personsRoot.getChildren()
                           .setAll(built.personItems());
                personsRoot.setExpanded(false);

                // Pure grouping node (like albumsRoot above) with two selectable children: the
                // original per-media resolution view, and the new per-folder-pair one. Selecting
                // either child shows its duplicates-review view (see onTreeSelectionChanged).
                TreeItem<LibraryTreeNode> duplicatesFileItem = new TreeItem<>(
                        new LibraryTreeNode("Files", null, LibraryTreeNode.NodeType.DUPLICATES_FILE_ROOT));
                TreeItem<LibraryTreeNode> duplicatesFolderItem = new TreeItem<>(
                        new LibraryTreeNode("Folders", null, LibraryTreeNode.NodeType.DUPLICATES_FOLDER_ROOT));
                TreeItem<LibraryTreeNode> duplicatesRoot = new TreeItem<>(
                        new LibraryTreeNode("Duplicates", null, LibraryTreeNode.NodeType.DUPLICATES_ROOT));
                duplicatesRoot.getChildren()
                              .setAll(duplicatesFileItem, duplicatesFolderItem);
                duplicatesRoot.setExpanded(false);

                TreeItem<LibraryTreeNode> invisibleRoot = new TreeItem<>();
                invisibleRoot.getChildren()
                             .setAll(foldersRoot, timelineRoot, albumsRoot, personsRoot, duplicatesRoot);
                replaceRoot(invisibleRoot, reloadView);
            })
            .run();
    }

    /**
     * Swaps in a freshly built tree, keeping what was expanded and selected. If the selected node
     * no longer exists, its closest remaining ancestor is selected and shown.
     */
    private void replaceRoot(TreeItem<LibraryTreeNode> newRoot, boolean reloadView) {
        TreeItem<LibraryTreeNode> oldRoot = libraryTreeView.getRoot();
        TreeItem<LibraryTreeNode> selected = libraryTreeView.getSelectionModel()
                                                            .getSelectedItem();
        List<String> selectedPath = new ArrayList<>();
        for (TreeItem<LibraryTreeNode> item = selected; item != null && item.getValue() != null; item = item.getParent()) {
            selectedPath.addFirst(key(item.getValue()));
        }
        Set<String> expanded = new HashSet<>();
        if (oldRoot != null) {
            collectExpanded(oldRoot, "", expanded);
        }

        keepingView = !reloadView;
        try {
            libraryTreeView.setRoot(newRoot);
            if (oldRoot != null) {
                restoreExpanded(newRoot, "", expanded);
            }
            TreeItem<LibraryTreeNode> target = newRoot;
            int                       depth  = 0;
            while (depth < selectedPath.size()) {
                String wanted = selectedPath.get(depth);
                Optional<TreeItem<LibraryTreeNode>> child = target.getChildren()
                                                                  .stream()
                                                                  .filter(c -> key(c.getValue()).equals(wanted))
                                                                  .findFirst();
                if (child.isEmpty()) {
                    break;
                }
                target = child.get();
                depth++;
            }
            keepingView = keepingView && depth == selectedPath.size();
            if (depth > 0) {
                libraryTreeView.getSelectionModel()
                               .select(target);
            }
        } finally {
            keepingView = false;
        }
    }

    private static void collectExpanded(TreeItem<LibraryTreeNode> item, String path, Set<String> target) {
        for (TreeItem<LibraryTreeNode> child : item.getChildren()) {
            String childPath = path + "/" + key(child.getValue());
            if (child.isExpanded()) {
                target.add(childPath);
            }
            collectExpanded(child, childPath, target);
        }
    }

    private static void restoreExpanded(TreeItem<LibraryTreeNode> item, String path, Set<String> expanded) {
        for (TreeItem<LibraryTreeNode> child : item.getChildren()) {
            String childPath = path + "/" + key(child.getValue());
            child.setExpanded(expanded.contains(childPath));
            restoreExpanded(child, childPath, expanded);
        }
    }

    // Names carry counts, so the payload identifies a node where there is one
    private static String key(LibraryTreeNode node) {
        Object identity = node.payload() != null
                ? node.payload()
                : node.type() == LibraryTreeNode.NodeType.IMPORT_ROOT ? node.displayName() : "";
        return node.type() + ":" + identity;
    }

    private record BuiltTreeSections(List<TreeItem<LibraryTreeNode>> folderItems,
                                     List<TreeItem<LibraryTreeNode>> timelineItems,
                                     List<TreeItem<LibraryTreeNode>> albumItems,
                                     List<TreeItem<LibraryTreeNode>> personItems) {}

    /**
     * Refreshes the Albums and People sections of the tree when the AI pipeline completes.
     * Cheaper than a full rebuild: leaves the Folders and Timeline sections untouched.
     */
    @EventListener
    public void onAiPipelineComplete(AiPipelineCompleteEvent event) {
        log.info("AI pipeline complete — refreshing Albums and People tree sections");
        Flow.begin()
            .bg(() -> new BuiltAlbumsAndPeople(buildAlbumItems(), buildPersonItems()))
            .fx(built -> {
                TreeItem<LibraryTreeNode> root = libraryTreeView.getRoot();
                if (root == null) {
                    return;
                }
                ObservableList<TreeItem<LibraryTreeNode>> children = root.getChildren();
                if (children.size() < 4) {
                    return;
                }
                children.get(2)
                        .getChildren()
                        .setAll(built.albumItems());
                children.get(3)
                        .getChildren()
                        .setAll(built.personItems());
            })
            .report("Could not refresh the library tree");
    }

    private record BuiltAlbumsAndPeople(List<TreeItem<LibraryTreeNode>> albumItems,
                                        List<TreeItem<LibraryTreeNode>> personItems) {}

    /**
     * Keeps the "Last Import" tree item's label in sync with the run in progress — no tree
     * rebuild, just updates that one node's {@code displayName}. The stats *view* itself (if
     * currently open) refreshes independently off the same event, see {@code ImportStatsController}.
     */
    @EventListener
    public void onImportStatsUpdated(ImportStatsUpdatedEvent event) {
        String label = importStatsLabel(event.getStats());
        runOnFxThread(() -> {
            TreeItem<LibraryTreeNode> root = libraryTreeView.getRoot();
            if (root == null) {
                return;
            }
            for (TreeItem<LibraryTreeNode> section : root.getChildren()) {
                if (section.getValue() == null || section.getValue()
                                                         .type() != LibraryTreeNode.NodeType.FOLDERS_ROOT) {
                    continue;
                }
                for (TreeItem<LibraryTreeNode> child : section.getChildren()) {
                    if (child.getValue() != null && child.getValue()
                                                         .type() == LibraryTreeNode.NodeType.IMPORT_STATS) {
                        LibraryTreeNode value = child.getValue();
                        child.setValue(new LibraryTreeNode(label, value.payload(), value.type()));
                        return;
                    }
                }
            }
        });
    }

    @EventListener
    public void onTreeUpdateEvent(TreeViewUpdateEvent event) {
        TreeItem<LibraryTreeNode> root = libraryTreeView.getRoot();
        if (root == null) {
            return;
        }
        switch (event.getPayload()) {
            case TreeViewUpdatePayload.PersonRename(long personId, String newName) ->
                    findSection(root, LibraryTreeNode.NodeType.PERSONS_ROOT).flatMap(section -> findPersonNode(section, personId))
                                                                            .ifPresent(item -> runOnFxThread(() ->
                                                                                    renameInPlace(item, newName)));
            case TreeViewUpdatePayload.PersonDelete(long personId) ->
                    findSection(root, LibraryTreeNode.NodeType.PERSONS_ROOT).ifPresent(section ->
                            findPersonNode(section, personId).ifPresent(item ->
                                    runOnFxThread(() -> section.getChildren()
                                                               .remove(item))));
            case TreeViewUpdatePayload.AlbumRename(long albumId, String newName) ->
                    findSection(root, LibraryTreeNode.NodeType.ALBUMS_ROOT).flatMap(albumsSection -> findAlbumNode(albumsSection, albumId))
                                                                           .ifPresent(item -> runOnFxThread(() ->
                                                                                   renameInPlace(item, newName)));
            case TreeViewUpdatePayload.CustomAlbumRename(long customAlbumId, String newName) ->
                    findSection(root, LibraryTreeNode.NodeType.ALBUMS_ROOT)
                            .flatMap(this::findCustomAlbumGroupRoot)
                            .flatMap(customRoot -> findCustomAlbumNode(customRoot, customAlbumId))
                            .ifPresent(item -> runOnFxThread(() -> renameInPlace(item, newName)));
            case TreeViewUpdatePayload.CustomAlbumDelete(long customAlbumId) ->
                    findSection(root, LibraryTreeNode.NodeType.ALBUMS_ROOT)
                            .flatMap(this::findCustomAlbumGroupRoot)
                            .ifPresent(customRoot -> findCustomAlbumNode(customRoot, customAlbumId)
                                    .ifPresent(item -> runOnFxThread(() -> {
                                        // Move the selection off the node first, so another album isn't opened
                                        libraryTreeView.getSelectionModel()
                                                       .select(customRoot);
                                        customRoot.getChildren()
                                                  .remove(item);
                                    })));
            case TreeViewUpdatePayload.CustomAlbumCreate(long customAlbumId, String name) ->
                    findSection(root, LibraryTreeNode.NodeType.ALBUMS_ROOT)
                            .flatMap(this::findCustomAlbumGroupRoot)
                            .ifPresent(customRoot -> runOnFxThread(() -> {
                                customRoot.getChildren()
                                          .add(new TreeItem<>(new LibraryTreeNode(name,
                                                  new NodePayload.CustomAlbumPayload(customAlbumId),
                                                  LibraryTreeNode.NodeType.ALBUM_CUSTOM)));
                                customRoot.setExpanded(true);
                            }));
            default -> throw new UnsupportedOperationException();
        }
    }

    private void renameInPlace(TreeItem<LibraryTreeNode> item, String newName) {
        LibraryTreeNode value = item.getValue();
        item.setValue(new LibraryTreeNode(newName, value.payload(), value.type()));
    }

    private Optional<TreeItem<LibraryTreeNode>> findSection(TreeItem<LibraryTreeNode> root, LibraryTreeNode.NodeType type) {
        for (TreeItem<LibraryTreeNode> section : root.getChildren()) {
            if (section.getValue() != null && section.getValue()
                                                     .type() == type) {
                return Optional.of(section);
            }
        }
        return Optional.empty();
    }

    private Optional<TreeItem<LibraryTreeNode>> findCustomAlbumGroupRoot(TreeItem<LibraryTreeNode> albumsSection) {
        return findSection(albumsSection, LibraryTreeNode.NodeType.ALBUM_CUSTOM_ROOT);
    }

    /**
     * Searches every album-kind group under Albums (Event/Location/Similarity, not Custom) for a
     * leaf whose {@link NodePayload.AlbumPayload} matches. Which specific group it's in doesn't
     * matter for rename — {@code album.id} is unique across all AI-generated types.
     */
    private Optional<TreeItem<LibraryTreeNode>> findAlbumNode(TreeItem<LibraryTreeNode> albumsSection, long lookupId) {
        for (TreeItem<LibraryTreeNode> group : albumsSection.getChildren()) {
            for (TreeItem<LibraryTreeNode> albumItem : group.getChildren()) {
                LibraryTreeNode node = albumItem.getValue();
                if (node != null && node.payload() instanceof NodePayload.AlbumPayload(long albumId)
                        && albumId == lookupId) {
                    return Optional.of(albumItem);
                }
            }
        }
        return Optional.empty();
    }

    private Optional<TreeItem<LibraryTreeNode>> findCustomAlbumNode(TreeItem<LibraryTreeNode> customRoot, long lookupId) {
        for (TreeItem<LibraryTreeNode> item : customRoot.getChildren()) {
            LibraryTreeNode node = item.getValue();
            if (node != null && node.payload() instanceof NodePayload.CustomAlbumPayload(long customAlbumId)
                    && customAlbumId == lookupId) {
                return Optional.of(item);
            }
        }
        return Optional.empty();
    }

    private Optional<TreeItem<LibraryTreeNode>> findPersonNode(TreeItem<LibraryTreeNode> section, long lookupId) {
        for (TreeItem<LibraryTreeNode> personItem : section.getChildren()) {
            LibraryTreeNode node = personItem.getValue();
            if (node != null && node.payload() instanceof NodePayload.PersonPayload(long personId)
                    && personId == lookupId) {
                return Optional.of(personItem);
            }
        }
        return Optional.empty();
    }

    private List<TreeItem<LibraryTreeNode>> buildFolderItems(long parentFolderId) {
        List<TreeItem<LibraryTreeNode>> items = new ArrayList<>();
        for (FolderRecord folder : folderRepository.findChildren(parentFolderId)) {
            TreeItem<LibraryTreeNode> item = new TreeItem<>(
                    new LibraryTreeNode(folder.getName(),
                            new NodePayload.FolderPayload(folder.getId()),
                            LibraryTreeNode.NodeType.FOLDER));
            item.getChildren()
                .addAll(buildFolderItems(folder.getId()));
            items.add(item);
        }
        return items;
    }

    private record AlbumTypeGroup(String albumType, String label, LibraryTreeNode.NodeType rootType,
                                  LibraryTreeNode.NodeType leafType) {}
}
