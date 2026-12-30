package com.github.curiousoddman.curious_images.domain.library;

import lombok.RequiredArgsConstructor;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static com.github.curiousoddman.curious_images.dbobj.Tables.CLUSTER;
import static com.github.curiousoddman.curious_images.dbobj.Tables.FACE;
import static com.github.curiousoddman.curious_images.dbobj.Tables.MEDIA;
import static com.github.curiousoddman.curious_images.dbobj.Tables.PERSON;

/**
 * Moves what the user decided about faces from a library entry that is about to be dropped to the
 * entry that replaces it. Both describe the same file.
 */
@Component
@RequiredArgsConstructor
public class FaceCarryOver {
    /**
     * Two boxes overlapping at least this much are taken to be the same face.
     */
    private static final double SAME_FACE_OVERLAP = 0.5;

    private final DSLContext         dsl;
    private final MediaRecordRemover remover;

    /**
     * @param clusters the face groups whose size has to be counted again
     */
    public record Result(Set<Long> clusters) {
    }

    public Result carryOver(long oldId, long keptId) {
        List<? extends Record> old      = faces(oldId);
        List<? extends Record> kept     = faces(keptId);
        Set<Long>              clusters = new HashSet<>();
        old.forEach(face -> addCluster(clusters, face));

        boolean keptNotAnalysed = kept.isEmpty() && !dsl.fetchExists(MEDIA,
                MEDIA.ID.eq(keptId)
                        .and(MEDIA.AI_FACE_DETECT_DONE.isTrue()));
        if (keptNotAnalysed) {
            // Nothing to clash with, so everything moves, and is not detected a second time
            if (!old.isEmpty()) {
                old.forEach(face -> move(face.get(FACE.ID), keptId));
                dsl.update(MEDIA)
                   .set(MEDIA.AI_FACE_DETECT_DONE, true)
                   .set(MEDIA.AI_FACE_EMBED_DONE, true)
                   .where(MEDIA.ID.eq(keptId))
                   .execute();
            }
            return new Result(clusters);
        }

        Set<Long>  matched  = new HashSet<>();
        List<Long> replaced = new ArrayList<>();
        for (Record face : old) {
            if (!isManual(face)) {
                continue;
            }
            Record same = kept.stream()
                              .filter(k -> !matched.contains(k.get(FACE.ID)))
                              .filter(k -> Objects.equals(k.get(FACE.FRAME_OFFSET_MS), face.get(FACE.FRAME_OFFSET_MS)))
                              .filter(k -> overlap(k, face) >= SAME_FACE_OVERLAP)
                              .max(java.util.Comparator.comparingDouble(k -> overlap(k, face)))
                              .orElse(null);
            if (same != null) {
                long sameId = same.get(FACE.ID);
                matched.add(sameId);
                if (isManual(same)) {
                    continue; // a decision made on the newer entry stands
                }
                addCluster(clusters, same);
                replaced.add(sameId);
                dsl.update(PERSON)
                   .set(PERSON.COVER_FACE_ID, face.get(FACE.ID))
                   .where(PERSON.COVER_FACE_ID.eq(sameId))
                   .execute();
            }
            move(face.get(FACE.ID), keptId);
        }
        remover.removeFaces(replaced);
        return new Result(clusters);
    }

    /**
     * Call once the old entry is gone.
     */
    public void finish(Result result) {
        for (Long cluster : result.clusters()) {
            dsl.update(CLUSTER)
               .set(CLUSTER.MEMBER_COUNT, dsl.fetchCount(FACE, FACE.CLUSTER_ID.eq(cluster)))
               .where(CLUSTER.ID.eq(cluster))
               .execute();
        }
    }

    private List<? extends Record> faces(long mediaId) {
        return dsl.selectFrom(FACE)
                  .where(FACE.MEDIA_ID.eq(mediaId))
                  .fetch();
    }

    private void move(long faceId, long mediaId) {
        dsl.update(FACE)
           .set(FACE.MEDIA_ID, mediaId)
           .where(FACE.ID.eq(faceId))
           .execute();
    }

    private static void addCluster(Set<Long> clusters, Record face) {
        if (face.get(FACE.CLUSTER_ID) != null) {
            clusters.add(face.get(FACE.CLUSTER_ID));
        }
    }

    private static boolean isManual(Record face) {
        return Boolean.TRUE.equals(face.get(FACE.ASSIGNMENT_LOCKED)) || Boolean.TRUE.equals(face.get(FACE.EXCLUDED));
    }

    /**
     * Intersection over union of the two face boxes.
     */
    private static double overlap(Record a, Record b) {
        double width = Math.min(a.get(FACE.BBOX_X)
                                 .doubleValue() + a.get(FACE.BBOX_W)
                                                   .doubleValue(),
                b.get(FACE.BBOX_X)
                 .doubleValue() + b.get(FACE.BBOX_W)
                                   .doubleValue())
                - Math.max(a.get(FACE.BBOX_X)
                            .doubleValue(), b.get(FACE.BBOX_X)
                                             .doubleValue());
        double height = Math.min(a.get(FACE.BBOX_Y)
                                  .doubleValue() + a.get(FACE.BBOX_H)
                                                    .doubleValue(),
                b.get(FACE.BBOX_Y)
                 .doubleValue() + b.get(FACE.BBOX_H)
                                   .doubleValue())
                - Math.max(a.get(FACE.BBOX_Y)
                            .doubleValue(), b.get(FACE.BBOX_Y)
                                             .doubleValue());
        if (width <= 0 || height <= 0) {
            return 0;
        }
        double shared = width * height;
        double total = a.get(FACE.BBOX_W)
                        .doubleValue() * a.get(FACE.BBOX_H)
                                          .doubleValue()
                + b.get(FACE.BBOX_W)
                   .doubleValue() * b.get(FACE.BBOX_H)
                                     .doubleValue() - shared;
        return shared / total;
    }
}
