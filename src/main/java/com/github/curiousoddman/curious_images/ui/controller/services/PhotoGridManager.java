package com.github.curiousoddman.curious_images.ui.controller.services;

import java.util.HashMap;
import java.io.File;
import com.github.curiousoddman.curious_images.domain.library.MissingMediaService;
import com.github.curiousoddman.curious_images.dbobj.tables.records.MediaTagRecord;
import com.github.curiousoddman.curious_images.dbobj.tables.records.TagEmbeddingRecord;
import com.github.curiousoddman.curious_images.dbobj.tables.records.ThumbnailRecord;
import com.github.curiousoddman.curious_images.domain.common.thumbnail.ThumbnailImage;
import com.github.curiousoddman.curious_images.model.GridCellData;
import com.github.curiousoddman.curious_images.model.Media;
import com.github.curiousoddman.curious_images.model.PersonDetails;
import com.github.curiousoddman.curious_images.persistence.AlbumPhotoRepository;
import com.github.curiousoddman.curious_images.persistence.DuplicateGroupRepository;
import com.github.curiousoddman.curious_images.persistence.MediaRepository;
import com.github.curiousoddman.curious_images.persistence.PersonRepository;
import com.github.curiousoddman.curious_images.persistence.PhotoTagRepository;
import com.github.curiousoddman.curious_images.persistence.ThumbnailRepository;
import com.github.curiousoddman.curious_images.ui.controller.custom.GridController;
import com.github.curiousoddman.curious_images.util.async.DelayedAction;
import com.github.curiousoddman.curious_images.util.async.Flow;
import com.github.curiousoddman.curious_images.util.async.jobs.JobManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static com.github.curiousoddman.curious_images.domain.common.thumbnail.ThumbnailUtils.hasCachedFile;

@Slf4j
@Component
@RequiredArgsConstructor
public class PhotoGridManager {
    private static final int THUMBNAIL_GEN_DEBOUNCE_MS = 150;

    private final MediaRepository          mediaRepository;
    private final AlbumPhotoRepository     albumPhotoRepository;
    private final PhotoTagRepository       photoTagRepository;
    private final PersonRepository         personRepository;
    private final DuplicateGroupRepository duplicateGroupRepository;
    private final ThumbnailRepository      thumbnailRepository;
    private final JobManager               jobManager;
    private final MissingMediaService      missingMediaService;

    private final Set<Long>     pendingThumbnailGenIds = new HashSet<>();
    private final DelayedAction thumbnailGenDebounce   = new DelayedAction(THUMBNAIL_GEN_DEBOUNCE_MS, TimeUnit.MILLISECONDS);

    private GridController gridController;

    public void initialize(GridController gridController) {
        this.gridController = gridController;
    }

    public void populate(List<Media> photos) {
        Flow.begin()
            .cancelledBy(gridController.beginLoad())
            .bg(() -> createData(photos))
            .fx(gridController::populatePhotoGrid)
            .run();
    }

    public void clear() {
        pendingThumbnailGenIds.clear();
        gridController.clear();
    }

    public void loadPhotosForFolder(long folderId) {
        Flow.begin()
            .cancelledBy(gridController.beginLoad())
            .bg(() -> mediaRepository.findMediaByFolderId(folderId))
            .bg(this::createData)
            .fx(gridController::populatePhotoGrid)
            .run();
    }

    public void loadPhotosForTimeline(int year, Integer month, Integer day) {
        Flow.begin()
            .cancelledBy(gridController.beginLoad())
            .bg(() -> mediaRepository.findByCaptureDate(year, month, day))
            .bg(this::createData)
            .fx(gridController::populatePhotoGrid)
            .run();
    }

    public void loadPhotosUndated() {
        Flow.begin()
            .cancelledBy(gridController.beginLoad())
            .bg(mediaRepository::findMediaByNullCaptureDate)
            .bg(this::createData)
            .fx(gridController::populatePhotoGrid)
            .run();
    }

    public void loadPhotosForAlbum(long albumId) {
        Flow.begin()
            .cancelledBy(gridController.beginLoad())
            .bg(() -> {
                List<Long> photoIds = albumPhotoRepository.findPhotoIdsByAlbumId(albumId);
                return photoIds.stream()
                               .map(mediaRepository::findMediaById)
                               .filter(Objects::nonNull)
                               .toList();
            })
            .bg(this::createData)
            .fx(gridController::populatePhotoGrid)
            .run();
    }

    public List<GridCellData> createData(List<Media> photos) {
        List<Long> ids = photos.stream()
                               .map(Media::getId)
                               .toList();

        Map<Long, Map<MediaTagRecord, TagEmbeddingRecord>> tags       = photoTagRepository.findForPhotos(ids);
        Map<Long, List<PersonDetails>>                     persons    = personRepository.findByPhotoIdsIn(ids);
        Map<Long, Integer>                                 duplicates = duplicateGroupRepository.countDuplicatesForPhotos(ids);
        Map<Long, ThumbnailRecord>                         thumbs     = thumbnailRepository.findByPhotoIds(ids);

        // Looking at files is when we learn whether they are still there
        Map<Long, Boolean> present = new HashMap<>();
        photos.forEach(media -> present.put(media.getId(), media.getAbsolutePath() != null
                && new File(media.getAbsolutePath()).isFile()));
        missingMediaService.report(present);

        List<Long> missing = new ArrayList<>();
        List<GridCellData> cellData = photos
                .stream()
                .map(media -> {
                    ThumbnailRecord thumbnail  = thumbs.get(media.getId());
                    String          thumbPath  = null;
                    if (thumbnail != null && hasCachedFile(thumbnail)) {
                        thumbPath = thumbnail.getCachePath();
                    } else if (present.getOrDefault(media.getId(), false)) {
                        missing.add(media.getId());
                    }
                    return new GridCellData(
                            media,
                            new ThumbnailImage(thumbPath),
                            tags.getOrDefault(media.getId(), Map.of()),
                            persons.getOrDefault(media.getId(), List.of()),
                            duplicates.getOrDefault(media.getId(), 0) > 1

                    );
                })
                .toList();

        if (!missing.isEmpty()) {
            queueThumbnailGeneration(missing);
        }

        return cellData;
    }

    private void queueThumbnailGeneration(List<Long> ids) {
        pendingThumbnailGenIds.addAll(ids);
        thumbnailGenDebounce.reSchedule(() -> {
            if (pendingThumbnailGenIds.isEmpty()) {
                return;
            }
            List<Long> batch = List.copyOf(pendingThumbnailGenIds);
            pendingThumbnailGenIds.clear();
            jobManager.submitThumbnailGenerationJob(batch);
        });
    }

}
