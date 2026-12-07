package cloud.aulasvirtuales.lms.material;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Interface: Materials
 *
 * Course material queries and writes for other modules (forums, assignments, quizzes, meetings, video). Implements
 * {@code MaterialService}.
 *
 * About:
 *
 *    - *Activity*: item whose content lives in another module ({@link ItemKind#isActivity()}); only the item in the unit is created here.
 *    - *Live*: item and section visible to students at a given time (published, or scheduled with their date already reached).
 *    - Operations that write require the current user's permission except those marked as system ones; the quota methods
 *      require a transaction where they say so because they take advisory locks (order: course before institution).
 */
public interface Materials {
    /**
     * Function: canEdit
     *
     * Tells whether the current user can edit the course material ({@code course:update} on its node). It does not look at the period: it
     * also decides draft reads.
     */
    boolean canEdit(UUID courseId);
    /**
     * Function: canView
     *
     * Tells whether the current user can see the published course material. It does not throw if the course does not exist (it returns
     * {@code false}), so as not to mark the caller's transaction as rollback-only.
     */
    boolean canView(UUID courseId);
    /**
     * Function: quota
     *
     * Effective quota and usage of files and video for the current institution.
     */
    QuotaView quota();
    /**
     * Function: checkFileUpload
     *
     * Early check of the current institution's file quota before signing an upload (the same one the material uses: READY usage plus
     * what recent PENDING tickets declared). It is not an atomic reservation.
     *
     * Parameters:
     *
     *    sizeBytes - Declared size of the upload.
     *
     * Throws:
     *
     *    DomainException with {@code UPLOAD_TOO_LARGE} (422) if it exceeds the per-file maximum or {@code QUOTA_EXCEEDED} (409) if it does not fit.
     */
    void checkFileUpload(long sizeBytes);
    /**
     * Function: checkFileQuotaAfterUpload
     *
     * The hard file-quota check when completing an upload that is already {@code READY}: it takes the institution's advisory lock (until
     * the end of the current transaction, which is mandatory) and checks real usage, like the material does on completion.
     *
     * If it does not fit it throws {@code QUOTA_EXCEEDED} (409) without marking the transaction for rollback: the caller deletes the file
     * inside the lock and commits. Lock order: the caller's own (course, activity) before the institution.
     *
     * Parameters:
     *
     *    justCompletedBytes - Size of the file that was just completed.
     */
    void checkFileQuotaAfterUpload(long justCompletedBytes);
    /**
     * Function: createActivityItem
     *
     * Creates a draft FORUM item at the end of the section. Requires {@code course:update} (403); 404 if the section does not belong to the
     * course. Publishing, scheduling, ordering and deleting the item use the normal material routes. The row is written (flushed) in the
     * current transaction: the caller can reference it by SQL in the same transaction.
     *
     * Returns:
     *
     *    The id of the created item.
     */
    UUID createActivityItem(UUID courseId, UUID sectionId, String title);
    /**
     * Function: createActivityItem
     *
     * Like {@link #createActivityItem(UUID, UUID, String)} but of the given activity type.
     *
     * Throws:
     *
     *    IllegalArgumentException if {@code kind} is not an activity ({@link ItemKind#isActivity()}).
     */
    UUID createActivityItem(UUID courseId, UUID sectionId, String title, ItemKind kind);
    /**
     * Function: createActivityItem
     *
     * Like {@link #createActivityItem(UUID, UUID, String, ItemKind)} but in the {@code block} part of the unit; null uses
     * {@link ItemBlock#defaultFor(ItemKind)} (the overloads without a block delegate here with that value).
     */
    UUID createActivityItem(UUID courseId, UUID sectionId, String title, ItemKind kind, ItemBlock block);
    /**
     * Function: section
     *
     * The section (unit) of the current institution with its visibility for students at {@code at}; empty if it does not exist. It does not
     * check permissions: the caller already validated access to the course.
     */
    Optional<SectionRef> section(UUID sectionId, Instant at);
    /**
     * Function: activityItem
     *
     * The course's FORUM item; empty if it does not exist or is not an activity. Requires being able to see the course.
     */
    Optional<ActivityItemView> activityItem(UUID courseId, UUID itemId);
    /**
     * Function: activityItem
     *
     * Like {@link #activityItem(UUID, UUID)} but only of the given activity type.
     */
    Optional<ActivityItemView> activityItem(UUID courseId, UUID itemId, ItemKind kind);
    /**
     * Function: videoItem
     *
     * The course's VIDEO item with the provider, status and declared duration of its video; empty if it does not exist, does not belong to
     * this course or is not a video. Same semantics as {@link #activityItem}: it requires being able to see the course (the caller checks
     * {@link #canView} first) and {@code visibleToCurrentUser} follows the same rule.
     */
    Optional<VideoItemView> videoItem(UUID courseId, UUID itemId);
    /**
     * Function: liveActivityItem
     *
     * The course's FORUM item only if it is visible to students at the instant {@code at} (item and section published, or scheduled
     * with their date reached); empty if it does not exist, is not an activity or is not yet visible. For scheduled jobs: it does not depend on the
     * current user nor require permissions ({@code visibleToCurrentUser} is always true).
     */
    Optional<ActivityItemView> liveActivityItem(UUID courseId, UUID itemId, Instant at);
    /**
     * Function: liveActivityItem
     *
     * Like {@link #liveActivityItem(UUID, UUID, Instant)} but only of the given activity type.
     */
    Optional<ActivityItemView> liveActivityItem(UUID courseId, UUID itemId, Instant at, ItemKind kind);
    /**
     * Function: renameActivityItem
     *
     * Renames a FORUM item ({@code course:update}); 404 if it is not one.
     */
    void renameActivityItem(UUID courseId, UUID itemId, String title);
    /**
     * Function: renameActivityItem
     *
     * Like {@link #renameActivityItem(UUID, UUID, String)} but only of the given activity type.
     */
    void renameActivityItem(UUID courseId, UUID itemId, String title, ItemKind kind);
    /**
     * Function: videoKnowledge
     *
     * Knowledge of the course's video items visible to the current user (editors: all; others: live section and item), in material
     * order; only those that have knowledge. Requires being able to see the course (404/403 as {@link #canView}).
     */
    List<VideoKnowledgeSummary> videoKnowledge(UUID courseId);
    /**
     * Function: searchVideoChunks
     *
     * Search by meaning in the chunks of the course's videos visible to the current user (same rule), with an already computed vector
     * ({@code AiGateway.embed}, outside any transaction) from the model {@code modelId}. Requires being able to see the course.
     *
     * Parameters:
     *
     *    courseId - Course.
     *    modelId  - Model with which {@code query} was computed.
     *    query    - Query vector.
     *    limit    - Maximum number of results; clamped to 1..20.
     *
     * Returns:
     *
     *    Matches; empty list if there are no videos or vectors for that model.
     */
    List<VideoChunkMatch> searchVideoChunks(UUID courseId, String modelId, float[] query, int limit);
    /**
     * Function: publishRecording
     *
     * Turns an already {@code READY} {@code COURSE_VIDEO} asset (an imported recording) into a ready S3 video item, as a draft, at the end
     * of the course section and in its {@link ItemBlock#LIVE} block: the same route as an uploaded S3 video (video quota, course-to-institution
     * lock). Requires being able to edit the course (403). Transactional on its own: the caller does not need (and must not have) a
     * long transaction.
     *
     * Throws:
     *
     *    DomainException with {@code NOT_FOUND} if the section does not belong to the course or the asset does not exist, is not ready or is not a course video;
     *    {@code RECORDING_ALREADY_PUBLISHED} (409) if the asset is already the video of an item of ANOTHER course (if it is of an item of this same
     *    course, the retry returns that item: idempotent); {@code QUOTA_EXCEEDED} (409) or {@code UPLOAD_TOO_LARGE} (422) if it does not fit.
     *
     * Returns:
     *
     *    The id of the item.
     */
    UUID publishRecording(UUID courseId, UUID sectionId, UUID assetId, String title, long sizeBytes, Integer durationSeconds, UUID createdBy);

    /**
     * Function: publishRecordingAsSystem
     *
     * Like {@link #publishRecording} but for the system (the recording import finishes with no user in session): it does not require
     * edit permission and the item is born {@code PUBLISHED} (visible to students immediately) rather than as a draft. Same section,
     * quota and idempotency rules; {@code createdBy} is the teacher who created the event.
     */
    UUID publishRecordingAsSystem(UUID courseId, UUID sectionId, UUID assetId, String title, long sizeBytes, Integer durationSeconds, UUID createdBy);
    /**
     * Function: meetingsEnabled
     *
     * Tells whether the current institution has video meetings enabled: the superadmin's switch or, when plan quotas are
     * enforced, the plan itself. {@code false} if the superadmin has never touched it and the plan does not include them.
     */
    boolean meetingsEnabled();
    /**
     * Function: meetingsProvider
     *
     * The video-meeting provider the current institution's new meetings use: the institution's own assignment when it has one, else the
     * platform setting {@code meetings.provider}, else {@code REALTIMEKIT}. It does not look at whether the provider is connected nor at
     * {@link #meetingsEnabled()}; existing events keep the provider they were created with.
     *
     * Returns:
     *
     *    {@code REALTIMEKIT} or {@code NEXORA}.
     */
    String meetingsProvider();
}
