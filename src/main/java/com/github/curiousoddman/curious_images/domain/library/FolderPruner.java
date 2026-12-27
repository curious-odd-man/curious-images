package com.github.curiousoddman.curious_images.domain.library;

import com.github.curiousoddman.curious_images.persistence.MissingMediaRepository;
import lombok.RequiredArgsConstructor;
import org.jooq.DSLContext;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.util.Collection;

import static com.github.curiousoddman.curious_images.dbobj.Tables.FOLDER;
import static com.github.curiousoddman.curious_images.dbobj.Tables.IMPORT_ROOT;
import static com.github.curiousoddman.curious_images.dbobj.Tables.MEDIA;

/**
 * Drops folder entries that no longer hold anything, walking up from the folders that just lost
 * media. A library root stays as long as its directory exists, unless it was only added by
 * "Locate files".
 */
@Component
@RequiredArgsConstructor
public class FolderPruner {
    private final DSLContext             dsl;
    private final FolderTree             folderTree;
    private final MissingMediaRepository missingRepository;

    public void prune(Collection<Long> folderIds) {
        FolderTree.Snapshot snapshot = folderTree.load();
        for (Long start : folderIds) {
            FolderTree.Folder folder = start == null ? null : snapshot.folders()
                                                                      .get(start);
            while (folder != null && isEmpty(folder.id())) {
                if (folder.parentId() == null) {
                    pruneRoot(folder);
                    break;
                }
                delete(folder.id());
                folder = snapshot.folders()
                                 .get(folder.parentId());
            }
        }
    }

    private boolean isEmpty(long folderId) {
        return !dsl.fetchExists(MEDIA, MEDIA.FOLDER_ID.eq(folderId))
                && !dsl.fetchExists(FOLDER, FOLDER.PARENT_FOLDER_ID.eq(folderId))
                && dsl.fetchExists(FOLDER, FOLDER.ID.eq(folderId));
    }

    private void pruneRoot(FolderTree.Folder root) {
        if (Files.isDirectory(root.path()) && !missingRepository.isTracked(root.rootId())) {
            return;
        }
        delete(root.id());
        if (!dsl.fetchExists(FOLDER, FOLDER.IMPORT_ROOT_ID.eq(root.rootId()))) {
            missingRepository.untrack(root.rootId());
            dsl.deleteFrom(IMPORT_ROOT)
               .where(IMPORT_ROOT.ID.eq(root.rootId()))
               .execute();
        }
    }

    private void delete(long folderId) {
        dsl.deleteFrom(FOLDER)
           .where(FOLDER.ID.eq(folderId))
           .execute();
    }
}
