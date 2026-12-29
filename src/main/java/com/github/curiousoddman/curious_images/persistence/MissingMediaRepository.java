package com.github.curiousoddman.curious_images.persistence;

import lombok.RequiredArgsConstructor;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.Table;
import org.jooq.impl.DSL;
import org.jooq.impl.SQLDataType;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.github.curiousoddman.curious_images.dbobj.Tables.IMPORT_ROOT;
import static com.github.curiousoddman.curious_images.dbobj.Tables.MEDIA;

/**
 * {@code media_missing} and {@code tracked_root}. Written with plain jOOQ, so it does not depend
 * on regenerated classes.
 */
@Repository
@RequiredArgsConstructor
public class MissingMediaRepository {
    private static final Table<Record>        MISSING     = DSL.table(DSL.unquotedName("media_missing"));
    private static final Field<Long>          MEDIA_ID    = DSL.field(DSL.unquotedName("media_id"), SQLDataType.BIGINT);
    private static final Field<LocalDateTime> DETECTED_AT = DSL.field(DSL.unquotedName("detected_at"), SQLDataType.LOCALDATETIME);
    private static final Table<Record>        TRACKED     = DSL.table(DSL.unquotedName("tracked_root"));
    private static final Field<Long>          ROOT_ID     = DSL.field(DSL.unquotedName("import_root_id"), SQLDataType.BIGINT);

    private final DSLContext dsl;

    public Set<Long> findAllMissing() {
        return new HashSet<>(dsl.select(MEDIA_ID)
                                .from(MISSING)
                                .fetch(MEDIA_ID));
    }

    public Set<Long> findFoldersOf(Collection<Long> mediaIds) {
        return new HashSet<>(dsl.selectDistinct(MEDIA.FOLDER_ID)
                                .from(MEDIA)
                                .where(MEDIA.ID.in(mediaIds))
                                .fetch(MEDIA.FOLDER_ID));
    }

    public Set<Long> findFoldersWithMissingMedia() {
        return new HashSet<>(dsl.selectDistinct(MEDIA.FOLDER_ID)
                                .from(MEDIA)
                                .where(MEDIA.ID.in(dsl.select(MEDIA_ID)
                                                      .from(MISSING)))
                                .fetch(MEDIA.FOLDER_ID));
    }

    public Set<Long> findFoldersWithPresentMedia() {
        return new HashSet<>(dsl.selectDistinct(MEDIA.FOLDER_ID)
                                .from(MEDIA)
                                .where(isPresent())
                                .fetch(MEDIA.FOLDER_ID));
    }

    /**
     * Whether any of these folders (not their subfolders) holds a file that is still there.
     */
    public boolean hasPresentMedia(Collection<Long> folderIds) {
        return dsl.fetchExists(dsl.selectOne()
                                  .from(MEDIA)
                                  .where(MEDIA.FOLDER_ID.in(folderIds))
                                  .and(isPresent()));
    }

    private Condition isPresent() {
        return DSL.notExists(dsl.selectOne()
                                .from(MISSING)
                                .where(MEDIA_ID.eq(MEDIA.ID)));
    }

    public void markMissing(Collection<Long> mediaIds, LocalDateTime now) {
        // Plain tables carry no key metadata here, so "insert if absent" is spelled out
        for (Long id : mediaIds) {
            if (!dsl.fetchExists(dsl.selectOne()
                                    .from(MISSING)
                                    .where(MEDIA_ID.eq(id)))) {
                dsl.insertInto(MISSING, MEDIA_ID, DETECTED_AT)
                   .values(id, now)
                   .execute();
            }
        }
    }

    public void clearMissing(Collection<Long> mediaIds) {
        if (!mediaIds.isEmpty()) {
            dsl.deleteFrom(MISSING)
               .where(MEDIA_ID.in(mediaIds))
               .execute();
        }
    }

    public void track(long importRootId) {
        if (!isTracked(importRootId)) {
            dsl.insertInto(TRACKED, ROOT_ID)
               .values(importRootId)
               .execute();
        }
    }

    public void untrack(long importRootId) {
        dsl.deleteFrom(TRACKED)
           .where(ROOT_ID.eq(importRootId))
           .execute();
    }

    public void untrackByPath(String rootPath) {
        dsl.select(IMPORT_ROOT.ID)
           .from(IMPORT_ROOT)
           .where(IMPORT_ROOT.PATH.eq(rootPath))
           .fetch(IMPORT_ROOT.ID)
           .forEach(this::untrack);
    }

    public boolean isTracked(long importRootId) {
        return dsl.fetchExists(dsl.selectOne()
                                  .from(TRACKED)
                                  .where(ROOT_ID.eq(importRootId)));
    }

    public List<Long> findTrackedRootIds() {
        return dsl.select(ROOT_ID)
                  .from(TRACKED)
                  .fetch(ROOT_ID);
    }
}
