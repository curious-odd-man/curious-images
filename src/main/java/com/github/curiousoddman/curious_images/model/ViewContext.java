package com.github.curiousoddman.curious_images.model;

/**
 * The collection a photo is being looked at in, when removing it from there is something else
 * than deleting the file.
 */
public sealed interface ViewContext {
    record CustomAlbum(long albumId) implements ViewContext {
    }

    record AiAlbum(long albumId) implements ViewContext {
    }

    record Person(long personId) implements ViewContext {
    }
}
