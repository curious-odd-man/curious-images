package com.github.curiousoddman.curious_images.domain.library;

import com.github.curiousoddman.curious_images.domain.common.thumbnail.ThumbnailCachePaths;
import com.github.curiousoddman.curious_images.domain.index.ClipVectorIndex;
import com.github.curiousoddman.curious_images.domain.index.FaceVectorIndex;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jooq.DSLContext;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import static com.github.curiousoddman.curious_images.dbobj.Tables.ALBUM;
import static com.github.curiousoddman.curious_images.dbobj.Tables.CUSTOM_ALBUM;
import static com.github.curiousoddman.curious_images.dbobj.Tables.DUPLICATE_GROUP;
import static com.github.curiousoddman.curious_images.dbobj.Tables.DUPLICATE_GROUP_MEMBER;
import static com.github.curiousoddman.curious_images.dbobj.Tables.FACE;
import static com.github.curiousoddman.curious_images.dbobj.Tables.MEDIA;
import static com.github.curiousoddman.curious_images.dbobj.Tables.PERSON;
import static com.github.curiousoddman.curious_images.dbobj.Tables.THUMBNAIL;

/**
 * Forgets media completely: database rows, cached thumbnails and search index entries. Never
 * touches the original files.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MediaRecordRemover {
    private final DSLContext          dsl;
    private final ThumbnailCachePaths cachePaths;
    private final ClipVectorIndex     clipIndex;
    private final FaceVectorIndex     faceIndex;

    public void remove(Collection<Long> mediaIds) {
        if (mediaIds.isEmpty()) {
            return;
        }
        List<Long> faceIds = dsl.select(FACE.ID)
                                .from(FACE)
                                .where(FACE.MEDIA_ID.in(mediaIds))
                                .fetch(FACE.ID);
        List<String> cacheFiles = new ArrayList<>(dsl.select(THUMBNAIL.CACHE_PATH)
                                                     .from(THUMBNAIL)
                                                     .where(THUMBNAIL.MEDIA_ID.in(mediaIds))
                                                     .fetch(THUMBNAIL.CACHE_PATH));
        cacheFiles.addAll(dsl.select(FACE.THUMBNAIL_ABSOLUTE_PATH)
                             .from(FACE)
                             .where(FACE.MEDIA_ID.in(mediaIds))
                             .fetch(FACE.THUMBNAIL_ABSOLUTE_PATH));

        dsl.transaction(cfg -> {
            DSLContext ctx = cfg.dsl();
            // References without ON DELETE CASCADE
            ctx.update(CUSTOM_ALBUM)
               .setNull(CUSTOM_ALBUM.COVER_PHOTO_ID)
               .where(CUSTOM_ALBUM.COVER_PHOTO_ID.in(mediaIds))
               .execute();
            ctx.update(ALBUM)
               .setNull(ALBUM.COVER_MEDIA_ID)
               .where(ALBUM.COVER_MEDIA_ID.in(mediaIds))
               .execute();
            if (!faceIds.isEmpty()) {
                ctx.update(PERSON)
                   .setNull(PERSON.COVER_FACE_ID)
                   .where(PERSON.COVER_FACE_ID.in(faceIds))
                   .execute();
            }
            List<Long> groups = ctx.selectDistinct(DUPLICATE_GROUP_MEMBER.DUPLICATE_GROUP_ID)
                                   .from(DUPLICATE_GROUP_MEMBER)
                                   .where(DUPLICATE_GROUP_MEMBER.MEDIA_ID.in(mediaIds))
                                   .fetch(DUPLICATE_GROUP_MEMBER.DUPLICATE_GROUP_ID);
            ctx.deleteFrom(DUPLICATE_GROUP_MEMBER)
               .where(DUPLICATE_GROUP_MEMBER.MEDIA_ID.in(mediaIds))
               .execute();
            for (Long group : groups) {
                int left = ctx.fetchCount(DUPLICATE_GROUP_MEMBER, DUPLICATE_GROUP_MEMBER.DUPLICATE_GROUP_ID.eq(group));
                if (left < 2) {
                    ctx.deleteFrom(DUPLICATE_GROUP_MEMBER)
                       .where(DUPLICATE_GROUP_MEMBER.DUPLICATE_GROUP_ID.eq(group))
                       .execute();
                    ctx.deleteFrom(DUPLICATE_GROUP)
                       .where(DUPLICATE_GROUP.ID.eq(group))
                       .execute();
                }
            }
            // Cascades to everything else that hangs off media
            ctx.deleteFrom(MEDIA)
               .where(MEDIA.ID.in(mediaIds))
               .execute();
        });

        cacheFiles.forEach(this::deleteCacheFile);
        removeFromIndexes(mediaIds, faceIds);
    }

    /**
     * Removes single faces, leaving their media in place.
     */
    public void removeFaces(Collection<Long> faceIds) {
        if (faceIds.isEmpty()) {
            return;
        }
        List<String> cacheFiles = dsl.select(FACE.THUMBNAIL_ABSOLUTE_PATH)
                                     .from(FACE)
                                     .where(FACE.ID.in(faceIds))
                                     .fetch(FACE.THUMBNAIL_ABSOLUTE_PATH);
        dsl.deleteFrom(FACE)
           .where(FACE.ID.in(faceIds))
           .execute();
        cacheFiles.forEach(this::deleteCacheFile);
        removeFromIndexes(List.of(), new ArrayList<>(faceIds));
    }

    /**
     * Only ever deletes inside the thumbnail cache, whatever the database says.
     */
    public void deleteCacheFile(String cacheFile) {
        if (cacheFile == null || !cachePaths.isInCache(Path.of(cacheFile))) {
            return;
        }
        try {
            Files.deleteIfExists(Path.of(cacheFile));
        } catch (IOException e) {
            log.warn("Could not delete cached file {}", cacheFile, e);
        }
    }

    private void removeFromIndexes(Collection<Long> mediaIds, List<Long> faceIds) {
        try {
            for (Long id : mediaIds) {
                clipIndex.delete(id);
            }
            for (Long id : faceIds) {
                faceIndex.delete(id);
            }
            clipIndex.commit();
            faceIndex.commit();
        } catch (IOException e) {
            log.warn("Could not update the search indexes after removing {} item(s)", mediaIds.size(), e);
        }
    }
}
