package com.github.curiousoddman.curious_images.domain.shortcuts;

import com.github.curiousoddman.curious_images.model.ShortcutAction;
import com.github.curiousoddman.curious_images.persistence.KeyboardShortcutRepository;
import com.github.curiousoddman.curious_images.util.TimeProvider;
import jakarta.annotation.PostConstruct;
import javafx.scene.input.KeyCombination;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Single place every screen asks for a shortcut's current binding, and the only place bindings
 * get changed. Combines {@link ShortcutAction}'s compiled-in defaults with whatever overrides are
 * saved in {@code keyboard_shortcut} (loaded once at startup, kept in sync in memory after that —
 * same "load once, mutate the live copy, persist alongside it" shape as {@code AiSettingsService}).
 * <p>
 * Conflict policy (only one physical key combination can mean one thing at a time): rebinding an
 * action to a combination another action already uses clears the other action's binding
 * entirely — not "falls back to its default," since that could itself collide with a third
 * action. The caller (Settings UI) is expected to surface {@link UpdateResult#bumpedAction()} as
 * a visible warning; this class only enforces the invariant, it doesn't do UI.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ShortcutRegistry {

    /**
     * Sentinel stored in place of a real key-combination string when an action has been
     * explicitly unbound (bumped by a conflict) rather than simply never customized.
     * {@link KeyCombination#NO_MATCH} (already used elsewhere in this codebase — see
     * {@code StageManager}) is the in-memory equivalent: a combination that never matches any key
     * event.
     */
    private static final String UNBOUND_SENTINEL = "NONE";

    private final KeyboardShortcutRepository repository;
    private final TimeProvider               timeProvider;

    private final Map<ShortcutAction, KeyCombination> overrides = new ConcurrentHashMap<>();

    @PostConstruct
    public void load() {
        for (var record : repository.findAll()) {
            ShortcutAction.fromId(record.getActionId())
                          .ifPresentOrElse(action -> overrides.put(action, parse(record.getKeyCombination())),
                                  () -> log.warn("Saved shortcut for unknown action id '{}' ignored (stale after a rename/removal?)",
                                          record.getActionId()));
        }
    }

    private KeyCombination parse(String stored) {
        if (UNBOUND_SENTINEL.equals(stored)) {
            return KeyCombination.NO_MATCH;
        }
        try {
            return KeyCombination.valueOf(stored);
        } catch (Exception e) {
            log.warn("Could not parse saved key combination '{}', ignoring", stored, e);
            return KeyCombination.NO_MATCH;
        }
    }

    public KeyCombination resolve(ShortcutAction action) {
        return overrides.getOrDefault(action, action.defaultCombination());
    }

    /**
     * For the Keyboard Shortcuts settings tab — every action with its currently-effective binding.
     */
    public Map<ShortcutAction, KeyCombination> currentBindings() {
        Map<ShortcutAction, KeyCombination> result = new EnumMap<>(ShortcutAction.class);
        for (ShortcutAction action : ShortcutAction.values()) {
            result.put(action, resolve(action));
        }
        return result;
    }

    public record UpdateResult(Optional<ShortcutAction> bumpedAction) {
    }

    /**
     * Rebinds {@code action} to {@code newCombination}, persisting it. If another action was
     * already using that exact combination, that other action is unbound (see class javadoc) and
     * returned in the result so the caller can warn about it.
     */
    public UpdateResult updateBinding(ShortcutAction action, KeyCombination newCombination) {
        ShortcutAction bumped = null;
        for (ShortcutAction other : ShortcutAction.values()) {
            if (other != action && resolve(other).equals(newCombination)) {
                bumped = other;
                break;
            }
        }

        var now = timeProvider.now();
        if (bumped != null) {
            repository.upsert(bumped.id(), UNBOUND_SENTINEL, now);
            overrides.put(bumped, KeyCombination.NO_MATCH);
        }
        repository.upsert(action.id(), newCombination.getName(), now);
        overrides.put(action, newCombination);

        return new UpdateResult(Optional.ofNullable(bumped));
    }

    /**
     * Removes any saved override, reverting the action to its compiled-in default.
     */
    public void resetToDefault(ShortcutAction action) {
        repository.delete(action.id());
        overrides.remove(action);
    }
}
