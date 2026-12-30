package com.github.curiousoddman.curious_images.domain.common.thumbnail;

import com.github.curiousoddman.curious_images.event.model.ThumbnailsReadyEvent;
import com.github.curiousoddman.curious_images.model.Media;
import com.github.curiousoddman.curious_images.persistence.MediaRepository;
import com.github.curiousoddman.curious_images.persistence.ThumbnailRepository;
import com.github.curiousoddman.curious_images.util.ImageUtils;
import com.github.curiousoddman.curious_images.util.TimeProvider;
import com.github.curiousoddman.curious_images.util.async.Flow;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.opencv.core.Mat;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

/**
 * Generates thumbnails for media that are about to be shown. Runs through {@link Flow} and not
 * through the job queue, so browsing keeps working while a long job (import, AI pipeline) runs.
 * Progress is visible on the tiles themselves: a {@link ThumbnailsReadyEvent} is published per item.
 * <p>
 * Source files are read one at a time, which is kind to hard disks. Decoding, resizing and writing
 * happen on up to {@link #PARALLELISM} threads.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ThumbnailService {
    static final int PARALLELISM = Math.clamp(Runtime.getRuntime()
                                                     .availableProcessors() - 1, 1, 4);

    private final MediaRepository           mediaRepository;
    private final ThumbnailRepository       thumbnailRepository;
    private final ImageUtils                imageUtils;
    private final VideoThumbnailGenerator   videoThumbnailGenerator;
    private final ThumbnailGenerator        thumbnailGenerator;
    private final TimeProvider              timeProvider;
    private final ApplicationEventPublisher eventPublisher;

    /**
     * Limits how many decoded images are in memory.
     */
    private final Semaphore       slots      = new Semaphore(PARALLELISM);
    private final Object          sourceDisk = new Object();
    private final Set<Long>       inProgress = ConcurrentHashMap.newKeySet();
    private final Set<Long>       failed     = ConcurrentHashMap.newKeySet();
    private final ExecutorService workers    = Executors.newFixedThreadPool(PARALLELISM,
            Thread.ofPlatform()
                  .daemon()
                  .name("thumbnail-", 1)
                  .factory());

    // The queue; guarded by this
    private final Set<Long> onScreen = new LinkedHashSet<>();
    private final Set<Long> rest     = new LinkedHashSet<>();
    private       boolean   draining;

    /**
     * Generates thumbnails for what a view holds, in the given order. Replaces what was left of the
     * previous such request. Items on screen ({@link #prioritize}) still go first.
     */
    public void request(Collection<Long> mediaIds) {
        synchronized (this) {
            rest.clear();
            rest.addAll(mediaIds);
        }
        start();
    }

    /**
     * Adds to the current request without replacing it.
     */
    public void alsoRequest(Collection<Long> mediaIds) {
        synchronized (this) {
            rest.addAll(mediaIds);
        }
        start();
    }

    /**
     * These have just come on screen and need a thumbnail: do them before anything else.
     */
    public void prioritize(Collection<Long> mediaIds) {
        synchronized (this) {
            onScreen.addAll(mediaIds);
        }
        start();
    }

    /**
     * These have left the screen; they wait their turn with the rest, if they are part of it.
     */
    public synchronized void deprioritize(Collection<Long> mediaIds) {
        onScreen.removeAll(mediaIds);
    }

    /**
     * Re-creates one thumbnail (after rotation) without disturbing what a view has asked for.
     */
    public void regenerate(long mediaId) {
        Flow.begin()
            .bg(() -> mediaRepository.findMediaByIdIn(List.of(mediaId))
                                     .forEach(this::generateOne))
            .run();
    }

    /**
     * Whether the last attempt to generate this thumbnail failed.
     */
    public boolean isFailed(long mediaId) {
        return failed.contains(mediaId);
    }

    @PreDestroy
    public void close() {
        synchronized (this) {
            onScreen.clear();
            rest.clear();
        }
        workers.shutdown();
    }

    private void start() {
        synchronized (this) {
            if (draining || onScreen.isEmpty() && rest.isEmpty()) {
                return;
            }
            draining = true;
        }
        Flow.begin()
            .bg(this::drain)
            .run();
    }

    private synchronized Long next() {
        Set<Long>      queue    = onScreen.isEmpty() ? rest : onScreen;
        Iterator<Long> iterator = queue.iterator();
        if (!iterator.hasNext()) {
            draining = false;
            return null;
        }
        Long id = iterator.next();
        onScreen.remove(id);
        rest.remove(id);
        return id;
    }

    private void drain() {
        for (Long id = next(); id != null; id = next()) {
            try {
                ensureThumbnail(id);
            } catch (Exception e) {
                log.warn("Could not generate thumbnail for media {}", id, e);
            }
        }
    }

    private void ensureThumbnail(long mediaId) {
        if (inProgress.contains(mediaId)) {
            return; // it will be announced when it is finished
        }
        if (thumbnailRepository.findByMediaId(mediaId)
                               .filter(ThumbnailUtils::hasCachedFile)
                               .isPresent()) {
            eventPublisher.publishEvent(new ThumbnailsReadyEvent(this, Set.of(mediaId)));
            return;
        }
        mediaRepository.findMediaByIdIn(List.of(mediaId))
                       .stream()
                       .filter(media -> media.getAbsolutePath() != null)
                       .forEach(this::generateOne);
    }

    /**
     * Reads the source on the calling thread, then hands the rest to a worker.
     */
    private void generateOne(Media item) {
        long id = item.getId();
        slots.acquireUninterruptibly();
        boolean handedOver = false;
        try {
            inProgress.add(id);
            failed.remove(id);
            Path   file   = Path.of(item.getAbsolutePath());
            Source source = read(item, file);
            workers.execute(() -> {
                try {
                    write(id, file, source.decode());
                } catch (Exception | OutOfMemoryError e) {
                    fail(id, file, e);
                } finally {
                    inProgress.remove(id);
                    slots.release();
                }
            });
            handedOver = true;
        } catch (Exception | OutOfMemoryError e) {
            fail(id, Path.of(item.getAbsolutePath()), e);
        } finally {
            if (!handedOver) {
                inProgress.remove(id);
                slots.release();
            }
        }
    }

    private interface Source {
        BufferedImage decode() throws IOException;
    }

    private Source read(Media item, Path file) throws IOException {
        synchronized (sourceDisk) {
            if (item.isVideo()) {
                BufferedImage frame = videoThumbnailGenerator.extractFrame(file)
                                                             .orElseThrow(() -> new IOException("No video frame"));
                return () -> frame;
            }
            byte[] encoded = imageUtils.encodedImage(item.photo());
            return () -> {
                Mat mat = imageUtils.decodeForThumbnail(encoded, item.photo(), ThumbnailGenerator.LONGEST_EDGE);
                try {
                    return ImageUtils.toBufferedImage(mat);
                } finally {
                    mat.release();
                }
            };
        }
    }

    private void write(long mediaId, Path file, BufferedImage image) throws IOException {
        GeneratedThumbnail thumbnail = thumbnailGenerator.writeThumbnail(image, file, ThumbnailGenerator.LONGEST_EDGE);
        thumbnailRepository.upsertQuery(mediaId, thumbnail.cachePath()
                                                          .toString(),
                                   thumbnail.width(), thumbnail.height(), timeProvider.now())
                           .execute();
        eventPublisher.publishEvent(new ThumbnailsReadyEvent(this, Set.of(mediaId)));
    }

    private void fail(long mediaId, Path file, Throwable e) {
        if (e instanceof NoSuchFileException) {
            log.debug("No thumbnail for media {}: {} is not there", mediaId, file);
        } else {
            log.warn("Failed to generate thumbnail for media {} ({})", mediaId, file, e);
        }
        failed.add(mediaId);
        eventPublisher.publishEvent(new ThumbnailsReadyEvent(this, Set.of(mediaId)));
    }
}
