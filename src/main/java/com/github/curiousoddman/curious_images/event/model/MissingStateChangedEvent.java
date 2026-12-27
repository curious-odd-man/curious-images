package com.github.curiousoddman.curious_images.event.model;

import org.springframework.context.ApplicationEvent;

/**
 * Some file was found to be gone, or to be back.
 */
public class MissingStateChangedEvent extends ApplicationEvent {
    public MissingStateChangedEvent(Object source) {
        super(source);
    }
}
