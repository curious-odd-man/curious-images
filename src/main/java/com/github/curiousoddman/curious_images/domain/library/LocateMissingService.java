package com.github.curiousoddman.curious_images.domain.library;

import com.github.curiousoddman.curious_images.persistence.FolderRepository;
import com.github.curiousoddman.curious_images.persistence.ImportRootRepository;
import com.github.curiousoddman.curious_images.persistence.LibraryFileRepository;
import com.github.curiousoddman.curious_images.persistence.MissingMediaRepository;
import com.github.curiousoddman.curious_images.util.FileUtils;
import com.github.curiousoddman.curious_images.util.TimeProvider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jooq.DSLContext;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

import static com.github.curiousoddman.curious_images.dbobj.Tables.ALBUM;
import static com.github.curiousoddman.curious_images.dbobj.Tables.ALBUM_MEDIA;
import static com.github.curiousoddman.curious_images.dbobj.Tables.CUSTOM_ALBUM;
import static com.github.curiousoddman.curious_images.dbobj.Tables.CUSTOM_ALBUM_PHOTO;
import static com.github.curiousoddman.curious_images.dbobj.Tables.MEDIA;
import static com.github.curiousoddman.curious_images.dbobj.Tables.THUMBNAIL;

/**
 * "Locate files": searches a directory for missing media and points the library at what it finds.
 * A file matches when duplicate detection would call it the same: same extension and same
 * fingerprint. Media that was never fingerprinted is matched on file name and size.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LocateMissingService {
    private final DSLContext             dsl;
    private final LibraryFileRepository  fileRepository;
    private final MissingMediaRepository missingRepository;
    private final ImportRootRepository   importRootRepository;
    private final FolderRepository       folderRepository;
    private final ContentHasher          hasher;
    private final MediaRecordRemover     remover;
    private final FolderPruner           pruner;
    private final MissingMediaService    missingService;
    private final TimeProvider           timeProvider;
    private final FaceCarryOver          faceCarryOver;

    /**
     * @param searched    how many missing items were looked for
     * @param relinked    now pointing at their new location
     * @param merged      found to be in the library already; the old entry was folded into that one
     * @param byNameOnly  of the found ones, how many were matched on name and size only
     * @param addedFolder folder newly added to the library to hold found files, or {@code null}
     */
    public record Outcome(int searched, int relinked, int merged, int byNameOnly, Path addedFolder,
                          boolean cancelled) {
        public int found() {
            return relinked + merged;
        }
    }

    private record Candidate(Path path, long size) {
    }

    public Outcome locate(Collection<Long> mediaIds, Path directory, BooleanSupplier cancelled,
                          BiConsumer<Integer, Integer> progress) throws IOException {
        List<MediaFile> targets = new ArrayList<>(fileRepository.findByIds(mediaIds));
        missingService.check(targets);
        targets.removeIf(t -> !missingService.isMissing(t.id()));
        targets.sort(Comparator.comparingLong(MediaFile::id));

        Path root = directory.toAbsolutePath()
                             .normalize();
        Map<String, List<Candidate>> candidates = scan(root, targets, cancelled);
        Map<Path, String>            hashes     = new HashMap<>();
        fingerprint(targets, candidates, hashes, cancelled, progress);
        if (cancelled.getAsBoolean()) {
            return new Outcome(targets.size(), 0, 0, 0, null, true);
        }

        Map<String, Long> libraryPaths = new HashMap<>();
        fileRepository.findAll()
                      .forEach(f -> libraryPaths.put(f.path(), f.id()));

        Set<Path> used       = new HashSet<>();
        Set<Long> oldFolders = new HashSet<>();
        Path      added      = null;
        int       relinked   = 0;
        int       merged     = 0;
        int       byName     = 0;
        // Fingerprint matches first, so a name-only guess never takes a certain match away
        targets.sort(Comparator.comparing((MediaFile t) -> t.hash() == null));
        for (MediaFile target : targets) {
            Candidate match = pick(target, candidates.getOrDefault(target.extension(), List.of()), hashes,
                    used, libraryPaths);
            if (match == null) {
                continue;
            }
            used.add(match.path());
            if (target.hash() == null) {
                byName++;
            }
            Long existing = libraryPaths.get(match.path()
                                                  .toString());
            oldFolders.add(target.folderId());
            if (existing != null) {
                merge(target.id(), existing);
                merged++;
            } else {
                Path created = relink(target, match, root);
                added = created != null ? created : added;
                libraryPaths.put(match.path()
                                      .toString(), target.id());
                relinked++;
            }
        }
        pruner.prune(oldFolders);
        missingService.reload();
        return new Outcome(targets.size(), relinked, merged, byName, added, false);
    }

    private Map<String, List<Candidate>> scan(Path root, List<MediaFile> targets, BooleanSupplier cancelled)
            throws IOException {
        Set<String> extensions = new HashSet<>();
        targets.forEach(t -> extensions.add(t.extension()));
        Map<String, List<Candidate>> found = new HashMap<>();
        if (targets.isEmpty()) {
            return found;
        }
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                String extension = FileUtils.extensionOf(file.getFileName()
                                                             .toString());
                if (attrs.isRegularFile() && extensions.contains(extension)) {
                    found.computeIfAbsent(extension, k -> new ArrayList<>())
                         .add(new Candidate(file, attrs.size()));
                }
                return cancelled.getAsBoolean() ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                log.warn("Skipping unreadable {}", file, exc);
                return FileVisitResult.CONTINUE;
            }
        });
        found.values()
             .forEach(list -> list.sort(Comparator.comparing(c -> c.path()
                                                                   .toString())));
        return found;
    }

    private void fingerprint(List<MediaFile> targets, Map<String, List<Candidate>> candidates,
                             Map<Path, String> hashes, BooleanSupplier cancelled,
                             BiConsumer<Integer, Integer> progress) {
        List<Map.Entry<Candidate, String>> work = new ArrayList<>();
        candidates.forEach((extension, list) -> {
            Set<Long> sizes = new HashSet<>();
            targets.stream()
                   .filter(t -> t.hash() != null && t.extension()
                                                     .equals(extension))
                   .forEach(t -> sizes.add(t.size()));
            if (sizes.isEmpty()) {
                return;
            }
            boolean sizeMustMatch = hasher.type(extension) == com.github.curiousoddman.curious_images.domain.dedupe.HashType.FILE;
            list.stream()
                .filter(c -> !sizeMustMatch || sizes.contains(c.size()))
                .forEach(c -> work.add(Map.entry(c, extension)));
        });
        int done = 0;
        for (Map.Entry<Candidate, String> item : work) {
            if (cancelled.getAsBoolean()) {
                return;
            }
            Candidate candidate = item.getKey();
            String    hash      = hasher.hash(candidate.path(), item.getValue(), candidate.size());
            if (hash != null) {
                hashes.put(candidate.path(), hash);
            }
            progress.accept(++done, work.size());
        }
    }

    /**
     * Among several copies, prefers one that is not in the library yet, then one with the same
     * file name, then one whose parent folder has the same name.
     */
    private Candidate pick(MediaFile target, List<Candidate> candidates, Map<Path, String> hashes,
                           Set<Path> used, Map<String, Long> libraryPaths) {
        Path old = Path.of(target.path());
        String parent = old.getParent() == null || old.getParent()
                                                      .getFileName() == null
                ? ""
                : old.getParent()
                     .getFileName()
                     .toString();
        return candidates.stream()
                         .filter(c -> !used.contains(c.path()))
                         .filter(c -> target.hash() != null
                                 ? target.hash()
                                         .equals(hashes.get(c.path()))
                                 : c.size() == target.size() && c.path()
                                                                 .getFileName()
                                                                 .toString()
                                                                 .equalsIgnoreCase(target.filename()))
                         .min(Comparator.comparing((Candidate c) -> libraryPaths.containsKey(c.path()
                                                                                              .toString()))
                                        .thenComparing(c -> !c.path()
                                                              .getFileName()
                                                              .toString()
                                                              .equalsIgnoreCase(target.filename()))
                                        .thenComparing(c -> c.path()
                                                             .getParent()
                                                             .getFileName() == null || !c.path()
                                                                                         .getParent()
                                                                                         .getFileName()
                                                                                         .toString()
                                                                                         .equalsIgnoreCase(parent)))
                         .orElse(null);
    }

    /**
     * @return the folder added to the library for this file, or {@code null} if one already covered it
     */
    private Path relink(MediaFile target, Candidate match, Path searched) {
        Map<Path, Long> roots = new LinkedHashMap<>();
        importRootRepository.findAll()
                            .forEach(r -> roots.put(Path.of(r.getPath()), r.getId()));
        Path rootPath = roots.keySet()
                             .stream()
                             .filter(match.path()::startsWith)
                             .max(Comparator.comparingInt(Path::getNameCount))
                             .orElse(null);
        Path added = null;
        long rootId;
        if (rootPath == null) {
            rootPath = searched;
            rootId = importRootRepository.findOrCreate(searched.toString(), timeProvider.now());
            missingRepository.track(rootId);
            added = searched;
        } else {
            rootId = roots.get(rootPath);
        }
        long folderId = folderId(rootId, rootPath, match.path()
                                                        .getParent());

        List<String> thumbnails = dsl.select(THUMBNAIL.CACHE_PATH)
                                     .from(THUMBNAIL)
                                     .where(THUMBNAIL.MEDIA_ID.eq(target.id()))
                                     .fetch(THUMBNAIL.CACHE_PATH);
        dsl.transaction(cfg -> {
            DSLContext ctx = cfg.dsl();
            ctx.update(MEDIA)
               .set(MEDIA.ABSOLUTE_PATH, match.path()
                                              .toString())
               .set(MEDIA.FILENAME, match.path()
                                         .getFileName()
                                         .toString())
               .set(MEDIA.FOLDER_ID, folderId)
               .set(MEDIA.LAST_SEEN_AT, timeProvider.now())
               .where(MEDIA.ID.eq(target.id()))
               .execute();
            // The cached thumbnail is named after the old path; let it be made again
            ctx.deleteFrom(THUMBNAIL)
               .where(THUMBNAIL.MEDIA_ID.eq(target.id()))
               .execute();
        });
        thumbnails.forEach(remover::deleteCacheFile);
        missingRepository.clearMissing(List.of(target.id()));
        return added;
    }

    private long folderId(long rootId, Path rootPath, Path directory) {
        if (directory.equals(rootPath)) {
            Path name = rootPath.getFileName();
            return folderRepository.findOrCreate(rootId, null, "", name == null ? rootPath.toString() : name.toString());
        }
        long parent = folderId(rootId, rootPath, directory.getParent());
        return folderRepository.findOrCreate(rootId, parent, rootPath.relativize(directory)
                                                                     .toString(), directory.getFileName()
                                                                                           .toString());
    }

    /**
     * The file is already in the library under a newer entry: that one stays. Album memberships
     * and manual face assignments move to it and the old entry is removed.
     */
    private void merge(long oldId, long keptId) {
        FaceCarryOver.Result faces = faceCarryOver.carryOver(oldId, keptId);
        dsl.transaction(cfg -> {
            DSLContext ctx = cfg.dsl();
            for (Long albumId : ctx.select(CUSTOM_ALBUM_PHOTO.CUSTOM_ALBUM_ID)
                                   .from(CUSTOM_ALBUM_PHOTO)
                                   .where(CUSTOM_ALBUM_PHOTO.PHOTO_ID.eq(oldId))
                                   .fetch(CUSTOM_ALBUM_PHOTO.CUSTOM_ALBUM_ID)) {
                if (!ctx.fetchExists(CUSTOM_ALBUM_PHOTO, CUSTOM_ALBUM_PHOTO.CUSTOM_ALBUM_ID.eq(albumId)
                                                                                           .and(CUSTOM_ALBUM_PHOTO.PHOTO_ID.eq(keptId)))) {
                    ctx.update(CUSTOM_ALBUM_PHOTO)
                       .set(CUSTOM_ALBUM_PHOTO.PHOTO_ID, keptId)
                       .where(CUSTOM_ALBUM_PHOTO.CUSTOM_ALBUM_ID.eq(albumId)
                                                                .and(CUSTOM_ALBUM_PHOTO.PHOTO_ID.eq(oldId)))
                       .execute();
                }
            }
            for (Long albumId : ctx.select(ALBUM_MEDIA.ALBUM_ID)
                                   .from(ALBUM_MEDIA)
                                   .where(ALBUM_MEDIA.MEDIA_ID.eq(oldId))
                                   .fetch(ALBUM_MEDIA.ALBUM_ID)) {
                if (!ctx.fetchExists(ALBUM_MEDIA, ALBUM_MEDIA.ALBUM_ID.eq(albumId)
                                                                      .and(ALBUM_MEDIA.MEDIA_ID.eq(keptId)))) {
                    ctx.update(ALBUM_MEDIA)
                       .set(ALBUM_MEDIA.MEDIA_ID, keptId)
                       .where(ALBUM_MEDIA.ALBUM_ID.eq(albumId)
                                                  .and(ALBUM_MEDIA.MEDIA_ID.eq(oldId)))
                       .execute();
                }
            }
            ctx.update(CUSTOM_ALBUM)
               .set(CUSTOM_ALBUM.COVER_PHOTO_ID, keptId)
               .where(CUSTOM_ALBUM.COVER_PHOTO_ID.eq(oldId))
               .execute();
            ctx.update(ALBUM)
               .set(ALBUM.COVER_MEDIA_ID, keptId)
               .where(ALBUM.COVER_MEDIA_ID.eq(oldId))
               .execute();
        });
        remover.remove(List.of(oldId));
        faceCarryOver.finish(faces);
    }
}
