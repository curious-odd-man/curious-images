package com.github.curiousoddman.curious_images.ui.controller.services;

import com.github.curiousoddman.curious_images.dbobj.tables.records.MediaTagRecord;
import com.github.curiousoddman.curious_images.dbobj.tables.records.TagEmbeddingRecord;
import com.github.curiousoddman.curious_images.dbobj.tables.records.ThumbnailRecord;
import com.github.curiousoddman.curious_images.domain.common.thumbnail.ThumbnailImage;
import com.github.curiousoddman.curious_images.domain.common.thumbnail.ThumbnailService;
import com.github.curiousoddman.curious_images.domain.library.MissingMediaService;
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
import com.github.curiousoddman.curious_images.util.async.Flow;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;


@Slf4j
@Component
@RequiredArgsConstructor
public class PhotoGridManager {

    private final MediaRepository          mediaRepository;
    private final AlbumPhotoRepository     albumPhotoRepository;
    private final PhotoTagRepository       photoTagRepository;
    private final PersonRepository         personRepository;
    private final DuplicateGroupRepository duplicateGroupRepository;
    private final ThumbnailRepository      thumbnailRepository;
    private final ThumbnailService         thumbnailService;
    private final MissingMediaService      missingMediaService;


    private GridController gridController;

    public void initialize(GridController gridController) {
        this.gridController = gridController;
    }

    public void populate(List<Media> photos) {
        Flow.begin()
            .cancelledBy(gridController.beginLoad())
            .bg(() -> createData(photos))
            .fx(gridController::populatePhotoGrid)
            .onError(this::loadFailed);
    }

    public void clear() {
        gridController.clear();
    }

    public void loadPhotosForFolder(long folderId) {
        Flow.begin()
            .cancelledBy(gridController.beginLoad())
            .bg(() -> mediaRepository.findMediaByFolderId(folderId))
            .bg(this::createData)
            .fx(gridController::populatePhotoGrid)
            .onError(this::loadFailed);
    }

    public void loadPhotosForTimeline(int year, Integer month, Integer day) {
        Flow.begin()
            .cancelledBy(gridController.beginLoad())
            .bg(() -> mediaRepository.findByCaptureDate(year, month, day))
            .bg(this::createData)
            .fx(gridController::populatePhotoGrid)
            .onError(this::loadFailed);
    }

    public void loadPhotosUndated() {
        Flow.begin()
            .cancelledBy(gridController.beginLoad())
            .bg(mediaRepository::findMediaByNullCaptureDate)
            .bg(this::createData)
            .fx(gridController::populatePhotoGrid)
            .onError(this::loadFailed);
    }

    public void loadPhotosForAlbum(long albumId) {
        Flow.begin()
            .cancelledBy(gridController.beginLoad())
            .bg(() -> mediaRepository.findMediaInOrder(albumPhotoRepository.findPhotoIdsByAlbumId(albumId)))
            .bg(this::createData)
            .fx(gridController::populatePhotoGrid)
            .onError(this::loadFailed);
    }

    private void loadFailed(Throwable e) {
        gridController.displayError("Could not load these items");
        Flow.reportFailure("Could not load the photos", e);
    }

    public List<GridCellData> createData(List<Media> photos) {
        List<Long> ids = photos.stream()
                               .map(Media::getId)
                               .toList();

        Map<Long, Map<MediaTagRecord, TagEmbeddingRecord>> tags       = photoTagRepository.findForPhotos(ids);
        Map<Long, List<PersonDetails>>                     persons    = personRepository.findByPhotoIdsIn(ids);
        Map<Long, Integer>                                 duplicates = duplicateGroupRepository.countDuplicatesForPhotos(ids);
        Map<Long, ThumbnailRecord>                         thumbs     = thumbnailRepository.findByPhotoIds(ids);

        List<Long> withoutThumbnail = new ArrayList<>();
        List<GridCellData> cellData = photos
                .stream()
                .map(media -> {
                    ThumbnailRecord thumbnail = thumbs.get(media.getId());
                    String          thumbPath = thumbnail == null ? null : thumbnail.getCachePath();
                    if (thumbPath == null) {
                        withoutThumbnail.add(media.getId());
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

        if (!withoutThumbnail.isEmpty()) {
            thumbnailService.request(withoutThumbnail);
        }
        // Looking at files is slow on some drives, so the grid does not wait for it
        Flow.begin()
            .bg(() -> checkFiles(cellData))
            .run();

        return cellData;
    }

    /**
     * Records which originals are still there, and has thumbnails re-created whose cache file has
     * disappeared.
     */
    private void checkFiles(List<GridCellData> cellData) {
        Map<Long, Boolean> present = new HashMap<>();
        List<Long>         lost    = new ArrayList<>();
        for (GridCellData data : cellData) {
            String path = data.media()
                              .getAbsolutePath();
            present.put(data.mediaId(), path != null && new File(path).isFile());
            String cached = data.thumbnail()
                                .path();
            if (cached != null && !new File(cached).isFile()) {
                data.thumbnail()
                    .setPath(null);
                lost.add(data.mediaId());
            }
        }
        missingMediaService.report(present);
        if (!lost.isEmpty()) {
            thumbnailService.alsoRequest(lost);
        }
    }

}
