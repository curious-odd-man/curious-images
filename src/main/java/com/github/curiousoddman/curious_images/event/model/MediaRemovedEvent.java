package com.github.curiousoddman.curious_images.event.model;

import com.github.curiousoddman.curious_images.model.ViewContext;
import lombok.Getter;
import org.springframework.context.ApplicationEvent;

import java.util.Set;

/**
 * Media left the library ({@code from == null}) or just one collection ({@code from} says which).
 */
@Getter
public class MediaRemovedEvent extends ApplicationEvent {
    private final Set<Long>   mediaIds;
    private final ViewContext from;

    public MediaRemovedEvent(Object source, Set<Long> mediaIds, ViewContext from) {
        super(source);
        this.mediaIds = mediaIds;
        this.from = from;
    }
}
