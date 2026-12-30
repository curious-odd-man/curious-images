package com.github.curiousoddman.curious_images.domain.library;

import lombok.RequiredArgsConstructor;
import org.jooq.DSLContext;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.github.curiousoddman.curious_images.dbobj.Tables.FOLDER;
import static com.github.curiousoddman.curious_images.dbobj.Tables.IMPORT_ROOT;

/**
 * Snapshot of the library's folders.
 */
@Component
@RequiredArgsConstructor
public class FolderTree {
    private final DSLContext dsl;

    public record Folder(long id, long rootId, Long parentId, Path path) {
    }

    public record Snapshot(Map<Long, Folder> folders, Map<Long, List<Long>> children, Map<Long, Path> roots) {
        /**
         * The folder itself and everything below it, parents before children.
         */
        public List<Long> subtree(long folderId) {
            List<Long> result = new ArrayList<>();
            result.add(folderId);
            for (int i = 0; i < result.size(); i++) {
                result.addAll(children.getOrDefault(result.get(i), List.of()));
            }
            return result;
        }
    }

    public Snapshot load() {
        Map<Long, Path> roots = new HashMap<>();
        dsl.select(IMPORT_ROOT.ID, IMPORT_ROOT.PATH)
           .from(IMPORT_ROOT)
           .forEach(r -> roots.put(r.value1(), Path.of(r.value2())));
        Map<Long, Folder>     folders  = new HashMap<>();
        Map<Long, List<Long>> children = new HashMap<>();
        dsl.selectFrom(FOLDER)
           .forEach(r -> {
               Path   root     = roots.get(r.getImportRootId());
               String relative = r.getRelativePath();
               Path   path     = relative == null || relative.isEmpty() ? root : root.resolve(relative);
               folders.put(r.getId(), new Folder(r.getId(), r.getImportRootId(), r.getParentFolderId(), path));
               if (r.getParentFolderId() != null) {
                   children.computeIfAbsent(r.getParentFolderId(), k -> new ArrayList<>())
                           .add(r.getId());
               }
           });
        return new Snapshot(folders, children, roots);
    }
}
