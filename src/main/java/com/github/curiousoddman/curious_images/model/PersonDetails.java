package com.github.curiousoddman.curious_images.model;

public record PersonDetails(String personName, String thumbPath) {
    /**
     * People found by the AI have no name until the user gives them one.
     */
    public String displayName() {
        return personName == null || personName.isBlank() ? "unnamed" : personName;
    }
}
