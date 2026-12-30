package com.github.curiousoddman.curious_images.ui.controller.services;

import com.github.curiousoddman.curious_images.event.model.UserNotificationEvent;
import com.github.curiousoddman.curious_images.event.payload.ActionFailed;
import com.github.curiousoddman.curious_images.util.async.Flow;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * Turns failures reported through {@link Flow} into notifications.
 */
@Component
@RequiredArgsConstructor
public class FailureNotifications {
    private static final int MAX_REASON_LENGTH = 200;

    private final ApplicationEventPublisher eventPublisher;

    @PostConstruct
    public void register() {
        Flow.setFailureReporter((what, ex) ->
                eventPublisher.publishEvent(new UserNotificationEvent(this, new ActionFailed(what, reason(ex)))));
    }

    private static String reason(Throwable ex) {
        Throwable cause = ex;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        String text = cause.getMessage() == null ? cause.getClass()
                                                        .getSimpleName() : cause.getMessage();
        return text.length() > MAX_REASON_LENGTH ? text.substring(0, MAX_REASON_LENGTH) + "..." : text;
    }
}
