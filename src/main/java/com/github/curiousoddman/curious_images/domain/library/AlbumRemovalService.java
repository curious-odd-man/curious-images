package com.github.curiousoddman.curious_images.domain.library;

import com.github.curiousoddman.curious_images.dbobj.tables.records.FaceRecord;
import com.github.curiousoddman.curious_images.domain.ai.PersonCorrectionService;
import com.github.curiousoddman.curious_images.model.ViewContext;
import com.github.curiousoddman.curious_images.persistence.FaceRepository;
import lombok.RequiredArgsConstructor;
import org.jooq.DSLContext;
import org.springframework.stereotype.Service;

import java.util.Set;

import static com.github.curiousoddman.curious_images.dbobj.Tables.ALBUM;
import static com.github.curiousoddman.curious_images.dbobj.Tables.ALBUM_MEDIA;
import static com.github.curiousoddman.curious_images.dbobj.Tables.CUSTOM_ALBUM;
import static com.github.curiousoddman.curious_images.dbobj.Tables.CUSTOM_ALBUM_PHOTO;

/**
 * Takes media out of one album or person; the files and library entries stay.
 */
@Service
@RequiredArgsConstructor
public class AlbumRemovalService {
    private final DSLContext              dsl;
    private final FaceRepository          faceRepository;
    private final PersonCorrectionService personCorrectionService;

    public void remove(ViewContext context, Set<Long> mediaIds) {
        switch (context) {
            case ViewContext.CustomAlbum(long albumId) -> {
                dsl.deleteFrom(CUSTOM_ALBUM_PHOTO)
                   .where(CUSTOM_ALBUM_PHOTO.CUSTOM_ALBUM_ID.eq(albumId)
                                                            .and(CUSTOM_ALBUM_PHOTO.PHOTO_ID.in(mediaIds)))
                   .execute();
                dsl.update(CUSTOM_ALBUM)
                   .setNull(CUSTOM_ALBUM.COVER_PHOTO_ID)
                   .where(CUSTOM_ALBUM.ID.eq(albumId)
                                         .and(CUSTOM_ALBUM.COVER_PHOTO_ID.in(mediaIds)))
                   .execute();
            }
            case ViewContext.AiAlbum(long albumId) -> {
                dsl.deleteFrom(ALBUM_MEDIA)
                   .where(ALBUM_MEDIA.ALBUM_ID.eq(albumId)
                                              .and(ALBUM_MEDIA.MEDIA_ID.in(mediaIds)))
                   .execute();
                dsl.update(ALBUM)
                   .setNull(ALBUM.COVER_MEDIA_ID)
                   .where(ALBUM.ID.eq(albumId)
                                  .and(ALBUM.COVER_MEDIA_ID.in(mediaIds)))
                   .execute();
            }
            case ViewContext.Person(long personId) -> personCorrectionService.removeFacesFromClusters(
                    faceRepository.findByPersonId(personId)
                                  .stream()
                                  .filter(face -> mediaIds.contains(face.getMediaId()))
                                  .map(FaceRecord::getId)
                                  .toList());
        }
    }
}
