package com.github.curiousoddman.curious_images.persistence;

import com.github.curiousoddman.curious_images.dbobj.tables.records.KeyboardShortcutRecord;
import lombok.RequiredArgsConstructor;
import org.jooq.DSLContext;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

import static com.github.curiousoddman.curious_images.dbobj.Tables.KEYBOARD_SHORTCUT;

/**
 * Hand-written jOOQ repository for {@code keyboard_shortcut} — see {@code ShortcutRegistry} for
 * how this table's rows (overrides only) combine with {@code ShortcutAction}'s compiled-in
 * defaults into the actual bindings the app uses.
 */
@Repository
@RequiredArgsConstructor
public class KeyboardShortcutRepository {

    private final DSLContext dsl;

    public List<KeyboardShortcutRecord> findAll() {
        return dsl.selectFrom(KEYBOARD_SHORTCUT)
                  .fetch();
    }

    /**
     * Insert-or-replace: one row per {@code actionId}, so rebinding an action just overwrites its
     * existing override rather than accumulating history (spec/plan: no undo tracking here either,
     * consistent with the rest of this feature).
     */
    public void upsert(String actionId, String keyCombinationName, LocalDateTime now) {
        dsl.insertInto(KEYBOARD_SHORTCUT)
           .set(KEYBOARD_SHORTCUT.ACTION_ID, actionId)
           .set(KEYBOARD_SHORTCUT.KEY_COMBINATION, keyCombinationName)
           .set(KEYBOARD_SHORTCUT.UPDATED_AT, now)
           .onDuplicateKeyUpdate()
           .set(KEYBOARD_SHORTCUT.KEY_COMBINATION, keyCombinationName)
           .set(KEYBOARD_SHORTCUT.UPDATED_AT, now)
           .execute();
    }

    public void delete(String actionId) {
        dsl.deleteFrom(KEYBOARD_SHORTCUT)
           .where(KEYBOARD_SHORTCUT.ACTION_ID.eq(actionId))
           .execute();
    }
}
