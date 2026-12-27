package com.github.curiousoddman.curious_images.domain.library;

import com.github.curiousoddman.curious_images.persistence.LibraryFileRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Deletes library files from disk and then forgets them.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MediaDeletionService {
    private final LibraryFileRepository fileRepository;
    private final FolderTree            folderTree;
    private final MediaRecordRemover    remover;
    private final FolderPruner          pruner;
    private final MissingMediaService   missingService;
    private final RecycleBin            recycleBin;

    /**
     * What deleting a selection would do.
     *
     * @param recyclable   files that can go to the recycle bin
     * @param unrecyclable files on drives without one; deleting them is permanent
     * @param gone         entries whose file is already absent
     * @param folder       the folder being deleted, or {@code null} when deleting a selection
     */
    public record Plan(List<MediaFile> recyclable, List<MediaFile> unrecyclable, List<MediaFile> gone, Path folder) {
        public int count() {
            return recyclable.size() + unrecyclable.size() + gone.size();
        }

        public long bytes() {
            return MediaDeletionService.bytes(recyclable) + MediaDeletionService.bytes(unrecyclable);
        }

        public Set<Path> directories() {
            Set<Path> result = new LinkedHashSet<>();
            for (List<MediaFile> list : List.of(recyclable, unrecyclable, gone)) {
                list.forEach(f -> result.add(Path.of(f.path())
                                                 .getParent()));
            }
            return result;
        }
    }

    public record Outcome(Set<Long> removedIds, List<String> failures) {
    }

    public static long bytes(Collection<MediaFile> files) {
        return files.stream()
                    .mapToLong(MediaFile::size)
                    .sum();
    }

    public Plan plan(Collection<Long> mediaIds) {
        return plan(fileRepository.findByIds(mediaIds), null);
    }

    /**
     * Everything the library knows in a folder and below it.
     */
    public Plan planFolder(long folderId) {
        FolderTree.Snapshot snapshot = folderTree.load();
        FolderTree.Folder   folder   = snapshot.folders()
                                               .get(folderId);
        return plan(fileRepository.findByFolderIds(snapshot.subtree(folderId)), folder == null ? null : folder.path());
    }

    private Plan plan(List<MediaFile> files, Path folder) {
        List<MediaFile> recyclable   = new ArrayList<>();
        List<MediaFile> unrecyclable = new ArrayList<>();
        List<MediaFile> gone         = new ArrayList<>();
        for (MediaFile file : files) {
            Path path = Path.of(file.path());
            if (!Files.isRegularFile(path)) {
                gone.add(file);
                continue;
            }
            long size = file.size();
            try {
                size = Files.size(path);
            } catch (IOException e) {
                log.debug("Could not read the size of {}", path, e);
            }
            MediaFile actual = new MediaFile(file.id(), file.folderId(), file.path(), file.filename(),
                    file.extension(), size, file.hash());
            (recycleBin.isAvailableFor(path) ? recyclable : unrecyclable).add(actual);
        }
        return new Plan(recyclable, unrecyclable, gone, folder);
    }

    /**
     * @param permanentlyToo whether the user agreed to permanently delete {@link Plan#unrecyclable()}
     */
    public Outcome delete(Plan plan, boolean permanentlyToo) {
        Set<Long>    removed  = new LinkedHashSet<>();
        List<String> failures = new ArrayList<>();
        Set<Long>    folders  = new LinkedHashSet<>();
        List<MediaFile> files = new ArrayList<>(plan.recyclable());
        if (permanentlyToo) {
            files.addAll(plan.unrecyclable());
        }
        for (MediaFile file : files) {
            Path path = Path.of(file.path());
            try {
                // Asked again here: a file must never be handed to the bin on a drive without one
                if (recycleBin.isAvailableFor(path)) {
                    if (Files.exists(path) && !recycleBin.moveToBin(path)) {
                        failures.add(file.path() + ": could not be moved to the Recycle Bin");
                        continue;
                    }
                } else if (permanentlyToo) {
                    Files.deleteIfExists(path);
                } else {
                    failures.add(file.path() + ": the drive has no Recycle Bin");
                    continue;
                }
                forget(file, removed, folders);
            } catch (Exception e) {
                log.warn("Failed to delete {}", path, e);
                failures.add(file.path() + ": " + e.getMessage());
            }
        }
        plan.gone()
            .forEach(file -> forget(file, removed, folders));
        if (plan.folder() != null) {
            deleteEmptyDirectories(plan.folder());
        }
        pruner.prune(folders);
        missingService.reload();
        return new Outcome(removed, failures);
    }

    /**
     * "Delete from library": forgets entries whose files are gone. Anything that turns out to be
     * there again is kept.
     */
    public Outcome forgetMissing(Collection<Long> mediaIds) {
        List<MediaFile> files = fileRepository.findByIds(mediaIds);
        missingService.check(files);
        Set<Long> removed = new LinkedHashSet<>();
        Set<Long> folders = new LinkedHashSet<>();
        for (MediaFile file : files) {
            if (missingService.isMissing(file.id())) {
                forget(file, removed, folders);
            }
        }
        pruner.prune(folders);
        missingService.reload();
        return new Outcome(removed, List.of());
    }

    private void forget(MediaFile file, Set<Long> removed, Set<Long> folders) {
        remover.remove(List.of(file.id()));
        removed.add(file.id());
        folders.add(file.folderId());
    }

    /**
     * Removes the folder and its sub-folders where nothing at all is left in them.
     */
    private void deleteEmptyDirectories(Path folder) {
        if (!Files.isDirectory(folder)) {
            return;
        }
        try {
            Files.walkFileTree(folder, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
                    try {
                        Files.delete(dir);
                    } catch (DirectoryNotEmptyException e) {
                        log.debug("Keeping {}: it still has files", dir);
                    } catch (IOException e) {
                        log.warn("Could not remove empty folder {}", dir, e);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            log.warn("Could not clean up {}", folder, e);
        }
    }
}
