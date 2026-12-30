package com.github.curiousoddman.curious_images.domain.dedupe;

import com.github.curiousoddman.curious_images.domain.library.FolderPruner;
import com.github.curiousoddman.curious_images.domain.library.MediaRecordRemover;
import com.github.curiousoddman.curious_images.domain.library.MissingMediaService;
import com.github.curiousoddman.curious_images.model.DupResolveStrategy;
import com.github.curiousoddman.curious_images.model.DuplicateGroup;
import com.github.curiousoddman.curious_images.model.FolderDuplicatePair;
import com.github.curiousoddman.curious_images.model.Media;
import com.github.curiousoddman.curious_images.model.MediaWithThumbnail;
import com.github.curiousoddman.curious_images.model.PhotoFailure;
import com.github.curiousoddman.curious_images.persistence.DuplicateGroupRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.awt.*;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Resolves a duplicate group from the Duplicates tab: for each media being dropped, moves its
 * file to the OS recycle bin via {@link Desktop#moveToTrash(File)} and — only if that succeeds —
 * forgets it completely through {@link MediaRecordRemover} (database rows, cached thumbnails,
 * search index entries, and groups left with fewer than 2 members). A file that can't be trashed
 * (locked, unsupported platform) is reported back as a failure and stays in the library, so the DB
 * never loses track of a file that is still there.
 * <p>
 * Works identically for photos and videos (implementation plan §6 groups are exact-hash matches
 * within a single media type, but nothing about trash-then-delete is type-specific).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DuplicateResolutionService {
    private final DuplicateGroupRepository duplicateGroupRepository;
    private final MediaRecordRemover       mediaRecordRemover;
    private final FolderPruner             folderPruner;
    private final MissingMediaService      missingMediaService;

    /**
     * @param groupId      the group these photos belong to
     * @param photosToDrop the media to trash + delete — passed in directly (already loaded by
     *                     the controller from {@link DuplicateGroup}) to avoid a redundant fetch
     * @param strategy
     */
    public Result resolve(long groupId, List<Media> photosToDrop, DupResolveStrategy strategy) {
        if (strategy == DupResolveStrategy.KEEP_ALL) {
            duplicateGroupRepository.markGroupResolved(groupId);
            return new Result(List.of(), List.of());
        }
        List<Media>        trashed  = new ArrayList<>();
        List<PhotoFailure> failures = new ArrayList<>();
        trash(photosToDrop, trashed, failures);
        return new Result(forget(trashed), failures);
    }

    private void trash(List<Media> photos, List<Media> trashed, List<PhotoFailure> failures) {
        boolean trashSupported = Desktop.isDesktopSupported()
                && Desktop.getDesktop()
                          .isSupported(Desktop.Action.MOVE_TO_TRASH);
        for (Media photo : photos) {
            if (!trashSupported) {
                failures.add(new PhotoFailure(photo, "Recycle bin is not supported on this system"));
                continue;
            }
            File file = new File(photo.getAbsolutePath());
            try {
                // A file that's already gone (e.g. removed outside the app) is treated as
                // already-trashed rather than a failure, so the stale DB rows still get cleaned up.
                if (!file.isFile() || Desktop.getDesktop()
                                             .moveToTrash(file)) {
                    trashed.add(photo);
                } else {
                    failures.add(new PhotoFailure(photo, "The OS declined to move the file to the recycle bin"));
                }
            } catch (Exception e) {
                log.warn("Failed to move {} to the recycle bin", photo.getAbsolutePath(), e);
                failures.add(new PhotoFailure(photo, e.getMessage() == null ? e.toString() : e.getMessage()));
            }
        }
    }

    private List<Long> forget(List<Media> trashed) {
        if (trashed.isEmpty()) {
            return List.of();
        }
        List<Long> ids = trashed.stream()
                                .map(Media::getId)
                                .toList();
        mediaRecordRemover.remove(ids);
        folderPruner.prune(trashed.stream()
                                  .map(Media::getFolderId)
                                  .distinct()
                                  .toList());
        missingMediaService.reload();
        return ids;
    }

    /**
     * Folder-level resolution: applies the exact same per-media trash + DB-delete logic as
     * {@link #resolve} to every group in a {@link FolderDuplicatePair} in one pass.
     * <p>
     * For {@code KEEP_ALL}, every group in the pair is marked resolved with nothing deleted,
     * matching {@link #resolve}'s KEEP_ALL semantics. For every other strategy, the caller has
     * already turned the folder checkbox state into {@code keptFolderIds} — this method just
     * derives, per group, which of its member photos live outside that set and drops them:
     * <ul>
     *   <li>KEEP_CHECKED → caller passes the checked folder id(s)</li>
     *   <li>REMOVE_CHECKED → caller passes the unchecked folder id(s)</li>
     *   <li>REMOVE_ALL → caller passes an empty set</li>
     * </ul>
     * Because a group here always spans exactly two folders (see
     * {@link FolderDuplicateGroupingService}), this never has to guess which member to keep
     * within a folder — every media in a dropped folder is dropped, every media in a kept folder
     * survives.
     */
    public FolderPairResult resolveFolderPair(FolderDuplicatePair pair,
                                              DupResolveStrategy strategy,
                                              Set<Long> keptFolderIds) {
        List<Media>        trashed  = new ArrayList<>();
        List<PhotoFailure> failures = new ArrayList<>();

        for (DuplicateGroup group : pair.groups()) {
            if (strategy == DupResolveStrategy.KEEP_ALL) {
                duplicateGroupRepository.markGroupResolved(group.groupId());
                continue;
            }
            List<Media> toDrop = group.photos()
                                      .stream()
                                      .map(MediaWithThumbnail::media)
                                      .filter(p -> !keptFolderIds.contains(p.getFolderId()))
                                      .toList();
            trash(toDrop, trashed, failures);
        }

        return new FolderPairResult(forget(trashed), failures);
    }

    public record Result(List<Long> deletedPhotoIds, List<PhotoFailure> failures) {
    }

    public record FolderPairResult(List<Long> deletedPhotoIds, List<PhotoFailure> failures) {
    }
}
