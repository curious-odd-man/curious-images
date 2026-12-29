package com.github.curiousoddman.curious_images.domain.library;

import com.github.curiousoddman.curious_images.event.model.MissingStateChangedEvent;
import com.github.curiousoddman.curious_images.persistence.LibraryFileRepository;
import com.github.curiousoddman.curious_images.persistence.MissingMediaRepository;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.io.File;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Knows which library files are gone. The answers ({@link #isMissing}, {@link #isFolderMissing})
 * come from memory and are safe to ask on the FX thread; the {@code check} methods touch the disk
 * and are not.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MissingMediaService {
    /**
     * Above this many changed folders, one pass over the library is cheaper than checking each.
     */
    private static final int MAX_FOLDERS_TO_CHECK_ONE_BY_ONE = 20;

    private final MissingMediaRepository    missingRepository;
    private final LibraryFileRepository     fileRepository;
    private final FolderTree                folderTree;
    private final ApplicationEventPublisher eventPublisher;

    private final    Set<Long> missing        = ConcurrentHashMap.newKeySet();
    private volatile Set<Long> missingFolders = Set.of();

    @PostConstruct
    public void reload() {
        synchronized (this) {
            missing.clear();
            missing.addAll(missingRepository.findAllMissing());
            recomputeFolders();
        }
    }

    public boolean isMissing(long mediaId) {
        return missing.contains(mediaId);
    }

    /**
     * A folder is missing when it holds media (itself or below) and all of it is gone.
     */
    public boolean isFolderMissing(long folderId) {
        return missingFolders.contains(folderId);
    }

    public Set<Long> missingAmong(Collection<Long> mediaIds) {
        Set<Long> result = new HashSet<>(mediaIds);
        result.retainAll(missing);
        return result;
    }

    public void checkIds(Collection<Long> mediaIds) {
        check(fileRepository.findByIds(mediaIds));
    }

    public void checkRoot(long importRootId) {
        check(fileRepository.findByImportRoot(importRootId));
    }

    /**
     * Checks everything below a folder, but only if the folder itself is no longer there.
     */
    public void checkFolderIfGone(long folderId) {
        FolderTree.Snapshot snapshot = folderTree.load();
        FolderTree.Folder   folder   = snapshot.folders()
                                               .get(folderId);
        if (folder != null && !folder.path()
                                     .toFile()
                                     .isDirectory()) {
            check(fileRepository.findByFolderIds(snapshot.subtree(folderId)));
        }
    }

    public void check(Collection<MediaFile> files) {
        Map<Long, Boolean> present = new HashMap<>();
        for (MediaFile file : files) {
            present.put(file.id(), file.path() != null && new File(file.path()).isFile());
        }
        report(present);
    }

    /**
     * Records what a caller saw on disk: media id to "the file is there".
     */
    public void report(Map<Long, Boolean> present) {
        boolean changed;
        synchronized (this) {
            List<Long> gone = new ArrayList<>();
            List<Long> back = new ArrayList<>();
            present.forEach((id, there) -> {
                if (!there && !missing.contains(id)) {
                    gone.add(id);
                } else if (there && missing.contains(id)) {
                    back.add(id);
                }
            });
            changed = !gone.isEmpty() || !back.isEmpty();
            if (changed) {
                log.info("{} file(s) newly missing, {} found again", gone.size(), back.size());
                missingRepository.markMissing(gone, LocalDateTime.now());
                missingRepository.clearMissing(back);
                missing.addAll(gone);
                back.forEach(missing::remove);
                List<Long> changedIds = new ArrayList<>(gone);
                changedIds.addAll(back);
                updateFolders(changedIds);
            }
        }
        if (changed) {
            eventPublisher.publishEvent(new MissingStateChangedEvent(this));
        }
    }

    /**
     * Only the folders of the changed files, and those above them, can change their answer.
     */
    private void updateFolders(List<Long> changedMediaIds) {
        if (missing.isEmpty()) {
            missingFolders = Set.of();
            return;
        }
        Set<Long> changedFolders = missingRepository.findFoldersOf(changedMediaIds);
        if (changedFolders.size() > MAX_FOLDERS_TO_CHECK_ONE_BY_ONE) {
            recomputeFolders();
            return;
        }
        FolderTree.Snapshot snapshot = folderTree.load();
        Set<Long>           result   = new HashSet<>(missingFolders);
        Set<Long>           checked  = new HashSet<>();
        for (Long folderId : changedFolders) {
            boolean presentBelow = false;
            for (Long id : selfAndAncestors(snapshot, folderId)) {
                if (!checked.add(id)) {
                    break;
                }
                // A file that is still there is also below every folder further up
                presentBelow = presentBelow || missingRepository.hasPresentMedia(snapshot.subtree(id));
                if (presentBelow) {
                    result.remove(id);
                } else {
                    result.add(id);
                }
            }
        }
        missingFolders = Set.copyOf(result);
    }

    private void recomputeFolders() {
        if (missing.isEmpty()) {
            missingFolders = Set.of();
            return;
        }
        FolderTree.Snapshot snapshot = folderTree.load();
        Set<Long>           result   = new HashSet<>();
        for (Long folderId : missingRepository.findFoldersWithMissingMedia()) {
            result.addAll(selfAndAncestors(snapshot, folderId));
        }
        for (Long folderId : missingRepository.findFoldersWithPresentMedia()) {
            result.removeAll(selfAndAncestors(snapshot, folderId));
        }
        missingFolders = Set.copyOf(result);
    }

    private static List<Long> selfAndAncestors(FolderTree.Snapshot snapshot, Long folderId) {
        List<Long> result = new ArrayList<>();
        for (Long id = folderId; id != null && snapshot.folders()
                                                       .containsKey(id); id = snapshot.folders()
                                                                                      .get(id)
                                                                                      .parentId()) {
            result.add(id);
        }
        return result;
    }
}
