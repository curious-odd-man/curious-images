package com.github.curiousoddman.curious_images.domain.common.thumbnail;

import com.github.curiousoddman.curious_images.dbobj.tables.records.ThumbnailRecord;
import com.github.curiousoddman.curious_images.event.model.ThumbnailsReadyEvent;
import com.github.curiousoddman.curious_images.model.GridCellData;
import com.github.curiousoddman.curious_images.persistence.PhotoTagRepository;
import com.github.curiousoddman.curious_images.persistence.ThumbnailRepository;
import com.github.curiousoddman.curious_images.ui.controller.custom.GridCellController;
import com.github.curiousoddman.curious_images.util.async.Flow;
import javafx.scene.image.Image;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

import static com.github.curiousoddman.curious_images.ui.controller.custom.GridController.MAX_THUMBNAIL_DECODE_SIZE;

@Component
@RequiredArgsConstructor
public class ThumbnailUtils {
    private final ThumbnailRepository thumbnailRepository;
    private final PhotoTagRepository  photoTagRepository;
    private final ThumbnailService    thumbnailService;

    /**
     * @param gridData looks up any entry of the grid, including ones scrolled out of view, so
     *                 they show their thumbnail when scrolled to later
     */
    public void updateThumbnailImage(Map<Long, GridCellController> visiblePhotoCells,
                                     Function<Long, GridCellData> gridData,
                                     ThumbnailsReadyEvent event) {
        updateThumbnails(gridData, data -> {
            GridCellController cell = visiblePhotoCells.get(data.mediaId());
            if (cell != null && cell.getGridCellData() == data) {
                cell.showImage(data);
            }
        }, event);
    }

    /**
     * Records the new thumbnails in the grid data, then hands each changed entry to {@code show}.
     */
    public void updateThumbnails(Function<Long, GridCellData> gridData,
                                 Consumer<GridCellData> show,
                                 ThumbnailsReadyEvent event) {
        List<Long> ids = List.copyOf(event.getPhotoIds());
        Flow.begin()
            .bg(() -> thumbnailRepository.findByPhotoIds(ids))
            .fx(thumbs -> {
                for (Long id : ids) {
                    GridCellData data = gridData.apply(id);
                    if (data == null) {
                        continue;
                    }
                    ThumbnailRecord thumbnail = thumbs.get(id);
                    if (thumbnailService.isFailed(id)) {
                        data.thumbnail()
                            .setUnavailable();
                    } else if (thumbnail != null && hasCachedFile(thumbnail)) {
                        data.thumbnail()
                            .setPath(thumbnail.getCachePath());
                    } else {
                        continue;
                    }
                    show.accept(data);
                }
            })
            .run();
    }

    public static Image loadThumbnailImage(ThumbnailRecord thumbnail) {
        File file = new File(thumbnail.getCachePath());
        return new Image(file.toURI()
                             .toString(), MAX_THUMBNAIL_DECODE_SIZE, MAX_THUMBNAIL_DECODE_SIZE, true, true, true);
    }

    public static boolean hasCachedFile(ThumbnailRecord thumbnail) {
        return thumbnail.getCachePath() != null && new File(thumbnail.getCachePath()).isFile();
    }
}
