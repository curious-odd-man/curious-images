package com.github.curiousoddman.curious_images.domain.library;

import com.github.curiousoddman.curious_images.event.model.LibraryUpdatedEvent;
import com.github.curiousoddman.curious_images.util.async.jobs.BackgroundJob;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.nio.file.Path;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Runs {@link LocateMissingService} as a background job, so it has the usual progress bar and
 * Cancel button.
 */
@Slf4j
@RequiredArgsConstructor
public class LocateFilesJob extends BackgroundJob {
    public static final String PROCESS_NAME = "Locate files";

    private final LocateMissingService                   locateService;
    private final Set<Long>                              mediaIds;
    private final Path                                   directory;
    private final Consumer<LocateMissingService.Outcome> onFinished;
    private final Consumer<Throwable>                    onFailed;

    @Override
    public String getProcessName() {
        return PROCESS_NAME;
    }

    @Override
    public void runImpl() throws Exception {
        publishStarted("Searching " + directory);
        try {
            LocateMissingService.Outcome outcome = locateService.locate(mediaIds, directory,
                    this::isInterruptRequested,
                    (done, total) -> publishProgressThrottled("Comparing files", done, total,
                            directory.toString(), done.equals(total)));
            if (outcome.cancelled()) {
                publishInterrupted();
                return;
            }
            publishEnded("Found " + outcome.found() + " of " + outcome.searched());
            if (outcome.found() > 0) {
                eventPublisher.publishEvent(new LibraryUpdatedEvent(this));
            }
            onFinished.accept(outcome);
        } catch (Exception e) {
            log.error("Locating files in {} failed", directory, e);
            publishFailed(e);
            onFailed.accept(e);
            throw e;
        }
    }
}
