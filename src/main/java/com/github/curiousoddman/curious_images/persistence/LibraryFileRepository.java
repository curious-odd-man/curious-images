package com.github.curiousoddman.curious_images.persistence;

import com.github.curiousoddman.curious_images.domain.library.MediaFile;
import lombok.RequiredArgsConstructor;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

import static com.github.curiousoddman.curious_images.dbobj.Tables.FOLDER;
import static com.github.curiousoddman.curious_images.dbobj.Tables.MEDIA;
import static com.github.curiousoddman.curious_images.dbobj.Tables.MEDIA_HASH;

/**
 * The file side of {@code media}: where each item lives and its fingerprint, if it has one.
 */
@Repository
@RequiredArgsConstructor
public class LibraryFileRepository {
    private final DSLContext dsl;

    public List<MediaFile> findByIds(Collection<Long> mediaIds) {
        return mediaIds.isEmpty() ? List.of() : find(MEDIA.ID.in(mediaIds));
    }

    public List<MediaFile> findByFolderIds(Collection<Long> folderIds) {
        return folderIds.isEmpty() ? List.of() : find(MEDIA.FOLDER_ID.in(folderIds));
    }

    public List<MediaFile> findByImportRoot(long importRootId) {
        return find(MEDIA.FOLDER_ID.in(dsl.select(FOLDER.ID)
                                          .from(FOLDER)
                                          .where(FOLDER.IMPORT_ROOT_ID.eq(importRootId))));
    }

    public List<MediaFile> findAll() {
        return find(DSL.noCondition());
    }

    /**
     * A fingerprint only counts if it was taken from a file of the size now on record.
     */
    private List<MediaFile> find(Condition condition) {
        return dsl.select(MEDIA.ID, MEDIA.FOLDER_ID, MEDIA.ABSOLUTE_PATH, MEDIA.FILENAME, MEDIA.EXTENSION,
                          MEDIA.FILE_SIZE, MEDIA_HASH.CONTENT_HASH, MEDIA_HASH.HASHED_FILE_SIZE)
                  .from(MEDIA)
                  .leftJoin(MEDIA_HASH)
                  .on(MEDIA_HASH.MEDIA_ID.eq(MEDIA.ID))
                  .where(condition)
                  .fetch(r -> {
                      Long size   = r.get(MEDIA.FILE_SIZE);
                      Long hashed = r.get(MEDIA_HASH.HASHED_FILE_SIZE) == null
                              ? null
                              : ((Number) r.get(MEDIA_HASH.HASHED_FILE_SIZE)).longValue();
                      return new MediaFile(
                              r.get(MEDIA.ID),
                              r.get(MEDIA.FOLDER_ID),
                              r.get(MEDIA.ABSOLUTE_PATH),
                              r.get(MEDIA.FILENAME),
                              r.get(MEDIA.EXTENSION),
                              size == null ? 0 : size,
                              hashed != null && hashed.equals(size) ? r.get(MEDIA_HASH.CONTENT_HASH) : null);
                  });
    }
}
