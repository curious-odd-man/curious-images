package com.github.curiousoddman.curious_images.ui.controller.services;

import com.github.curiousoddman.curious_images.event.model.MediaRemovedEvent;

/**
 * A view that shows media and has to follow removals and files going missing. Called on the FX
 * thread.
 */
public interface LibraryContentListener {
    void onMediaRemoved(MediaRemovedEvent event);

    void onMissingStateChanged();
}
