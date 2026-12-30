package com.github.curiousoddman.curious_images.event.payload;

import java.util.List;

/**
 * Something the user asked for did not work.
 */
public record ActionFailed(String title, String reason) implements UserNotificationPayload {
    @Override
    public String getTitle() {
        return title;
    }

    @Override
    public List<String> getDescription() {
        return List.of(reason);
    }

    @Override
    public NotificationLevel getNotificationLevel() {
        return NotificationLevel.ERROR;
    }
}
