package com.github.curiousoddman.curious_images.domain.library;

import com.github.curiousoddman.curious_images.event.model.LibraryUpdatedEvent;
import com.github.curiousoddman.curious_images.persistence.LibraryFileRepository;
import com.github.curiousoddman.curious_images.persistence.MediaHashRepository;
import com.github.curiousoddman.curious_images.util.TimeProvider;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * After an import or rescan, fingerprints whatever has no fingerprint yet, so that "Locate files"
 * can recognise it later even if it gets renamed. Runs on its own low-priority thread rather than
 * the job queue, which also makes thumbnails and must not wait for this.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FingerprintService {
    private final LibraryFileRepository fileRepository;
    private final MediaHashRepository   hashRepository;
    private final ContentHasher         hasher;
    private final TimeProvider          timeProvider;

    private final    AtomicBoolean   queued   = new AtomicBoolean();
    private volatile boolean         stopped;
    private final    ExecutorService executor = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "fingerprint");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });

    @EventListener
    public void onLibraryUpdated(LibraryUpdatedEvent event) {
        if (queued.compareAndSet(false, true)) {
            executor.submit(this::fingerprintNew);
        }
    }

    void fingerprintNew() {
        queued.set(false);
        int done = 0;
        for (MediaFile file : fileRepository.findAll()) {
            if (stopped) {
                return;
            }
            if (file.hash() != null || file.path() == null || !Files.isRegularFile(Path.of(file.path()))) {
                continue;
            }
            try {
                String hash = hasher.hash(Path.of(file.path()), file.extension(), file.size());
                if (hash != null) {
                    hashRepository.upsertQuery(file.id(), hasher.type(file.extension())
                                                                .name(), hash, file.size(), timeProvider.now())
                                  .execute();
                    done++;
                }
            } catch (Exception e) {
                // E.g. the item was deleted while being read
                log.warn("Could not fingerprint {}", file.path(), e);
            }
        }
        log.info("Fingerprinted {} new file(s)", done);
    }

    @PreDestroy
    void stop() {
        stopped = true;
        executor.shutdownNow();
    }
}
