package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.ai.AiGateway;
import cloud.aulasvirtuales.lms.ai.EmbeddingRequest;
import cloud.aulasvirtuales.lms.ai.EmbeddingResponse;
import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.billing.UsageMeter;
import cloud.aulasvirtuales.lms.catalog.CourseDeleted;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.ItemBlock;
import cloud.aulasvirtuales.lms.material.ItemDeleted;
import cloud.aulasvirtuales.lms.material.ItemDeleting;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.ItemPublished;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.material.PublicationStatus;
import cloud.aulasvirtuales.lms.material.QuotaView;
import cloud.aulasvirtuales.lms.material.SectionRef;
import cloud.aulasvirtuales.lms.material.VideoChunkMatch;
import cloud.aulasvirtuales.lms.material.VideoItemView;
import cloud.aulasvirtuales.lms.material.VideoKnowledgeSummary;
import cloud.aulasvirtuales.lms.material.internal.MaterialViews.CourseMaterialView;
import cloud.aulasvirtuales.lms.material.internal.MaterialViews.ItemView;
import cloud.aulasvirtuales.lms.material.internal.MaterialViews.PlaybackView;
import cloud.aulasvirtuales.lms.material.internal.MaterialViews.SectionView;
import cloud.aulasvirtuales.lms.material.internal.MaterialViews.VideoKnowledgeDto;
import cloud.aulasvirtuales.lms.material.internal.MaterialViews.VideoSearchHit;
import cloud.aulasvirtuales.lms.material.internal.MaterialViews.VideoUploadTicket;
import cloud.aulasvirtuales.lms.material.internal.domain.CourseItem;
import cloud.aulasvirtuales.lms.material.internal.domain.CourseSection;
import cloud.aulasvirtuales.lms.material.internal.repo.CourseItemRepository;
import cloud.aulasvirtuales.lms.material.internal.repo.CourseSectionRepository;
import cloud.aulasvirtuales.lms.media.AnalysisRequested;
import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.RemoteUpload;
import cloud.aulasvirtuales.lms.media.RemoteVideo;
import cloud.aulasvirtuales.lms.media.VideoKnowledge;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.media.VideoStatusChanged;
import cloud.aulasvirtuales.lms.media.VideoView;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.media.YouTubeLink;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import java.net.URI;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Class: MaterialService
 *
 * Sections and items of a course's material. Implements {@link Materials} for the other modules.
 *
 * Every operation that changes positions first takes an advisory lock per course: that way two simultaneous reorderings are serialized
 * and positions stay dense (0..n-1) without colliding with the deferred UNIQUE.
 *
 * About:
 *
 *    - User writes go through {@link MaterialAccess#requireWrite}: {@code course:update} permission and then 409
 *      {@code COURSE_READ_ONLY} if the term is closed.
 *    - What a student sees is what is *live*: item and section published, or scheduled with their date reached ({@code Publication.live}).
 *    - Lock order (avoids deadlocks): course first and then institution ({@link QuotaService#lockInstitution()}).
 *    - Files and videos never pass through the server: they are uploaded through a presigned URL and here they are only signed, verified
 *      and recorded.
 */
@Service
@Transactional
public class MaterialService implements Materials {

    private static final Logger log = LoggerFactory.getLogger(MaterialService.class);

    static final int MAX_TITLE = 255;
    /** A class lasts more than 10 min: the S3 video URL is valid for 1 h and the player requests another if it expires. */
    /** Types uploaded directly to S3 (ADR-0028): browsers play them without transcoding. */
    static final Set<String> DIRECT_VIDEO_TYPES = Set.of("video/mp4", "video/webm");
    /** Type accepted (and signed in the URL) by the video service: lowercase and without parameters (spec VIDEO_SERVICE §2.2). */
    static final Pattern SERVICE_VIDEO_TYPE = Pattern.compile("^video/[a-z0-9.+-]+$");

    final CourseSectionRepository sections;
    final CourseItemRepository items;
    final MaterialAccess access;
    final MaterialViews views;
    final Assets assets;
    final Videos videos;
    final QuotaService quotas;
    final ApplicationEventPublisher events;
    final JdbcTemplate jdbc;
    final MeterRegistry meters;
    final TransactionTemplate tx;
    final TransactionTemplate newTx;
    final TransactionTemplate readTx;
    final VideoKnowledge knowledge;
    final AiGateway ai;
    final Entitlements entitlements;
    final UsageMeter usage;

    public MaterialService(CourseSectionRepository sections, CourseItemRepository items, MaterialAccess access, MaterialViews views,
                           Assets assets, Videos videos, QuotaService quotas, ApplicationEventPublisher events,
                           JdbcTemplate jdbc, MeterRegistry meters, PlatformTransactionManager txManager, VideoKnowledge knowledge,
                           AiGateway ai, Entitlements entitlements, UsageMeter usage) {
        this.usage = usage;
        this.sections = sections;
        this.items = items;
        this.access = access;
        this.views = views;
        this.assets = assets;
        this.videos = videos;
        this.quotas = quotas;
        this.events = events;
        this.jdbc = jdbc;
        this.meters = meters;
        this.tx = new TransactionTemplate(txManager);
        this.newTx = new TransactionTemplate(txManager);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.readTx = new TransactionTemplate(txManager);
        this.readTx.setReadOnly(true);
        this.knowledge = knowledge;
        this.ai = ai;
        this.entitlements = entitlements;
    }

    // ------------------------------------------------------------------ module API

    @Override
    @Transactional(readOnly = true)
    public boolean canEdit(UUID courseId) { return access.canEdit(courseId); }

    @Override
    @Transactional(readOnly = true)
    public boolean canView(UUID courseId) { return access.canView(courseId); }

    @Override
    @Transactional(readOnly = true)
    public QuotaView quota() { return quotas.current(); }

    @Override
    @Transactional(readOnly = true)
    public boolean meetingsEnabled() { return quotas.meetingsEnabled(); }

    @Override
    @Transactional(readOnly = true)
    public String meetingsProvider() { return quotas.meetingsProvider(); }

    @Override
    @Transactional(readOnly = true)
    public void checkFileUpload(long sizeBytes) { quotas.checkFileUpload(sizeBytes); }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = DomainException.class)
    public void checkFileQuotaAfterUpload(long justCompletedBytes) {
        quotas.lockInstitution();
        quotas.checkAfterUpload(justCompletedBytes);
    }

    @Override
    public UUID createActivityItem(UUID courseId, UUID sectionId, String title) {
        return createActivityItem(courseId, sectionId, title, ItemKind.FORUM);
    }

    @Override
    public UUID createActivityItem(UUID courseId, UUID sectionId, String title, ItemKind kind) {
        return createActivityItem(courseId, sectionId, title, kind, ItemBlock.defaultFor(kind));
    }

    @Override
    public UUID createActivityItem(UUID courseId, UUID sectionId, String title, ItemKind kind, ItemBlock block) {
        requireActivityKind(kind);
        access.requireWrite(courseId);
        lockCourse(courseId);
        CourseSection s = sections.findById(sectionId).filter(x -> x.getCourseId().equals(courseId))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        // saveAndFlush: the row already exists in the transaction, so the module that creates it can reference it (FK) via SQL
        return items.saveAndFlush(CourseItem.activity(UUID.randomUUID(), courseId, s.getId(), kind, requireTitle(title), nextItemPosition(s.getId()), userId(), block)).getId();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<SectionRef> section(UUID sectionId, Instant at) {
        return sections.findById(sectionId).map(s -> new SectionRef(s.getId(), s.getCourseId(), s.getTitle(), s.getPosition(), s.liveAt(at)));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ActivityItemView> activityItem(UUID courseId, UUID itemId) {
        return activityItem(courseId, itemId, ItemKind.FORUM);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ActivityItemView> activityItem(UUID courseId, UUID itemId, ItemKind kind) {
        requireActivityKind(kind);
        CourseView c = access.requireView(courseId);
        return items.findById(itemId).filter(i -> i.getKind() == kind && i.getCourseId().equals(courseId)).map(i -> {
            return new ActivityItemView(i.getId(), i.getSectionId(), i.getTitle(), i.getStatus(), i.getPublishAt(), visibleToCurrentUser(c, i));
        });
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<VideoItemView> videoItem(UUID courseId, UUID itemId) {
        CourseView c = access.requireView(courseId);
        return items.findById(itemId).filter(i -> i.getKind() == ItemKind.VIDEO && i.getCourseId().equals(courseId) && i.getVideoId() != null)
                .flatMap(i -> videos.find(i.getVideoId()).map(v -> new VideoItemView(i.getId(), i.getSectionId(), i.getTitle(), v.provider(),
                        v.status(), v.durationSeconds(), visibleToCurrentUser(c, i))));
    }

    private static void requireActivityKind(ItemKind kind) {
        if (kind == null || !kind.isActivity()) throw new IllegalArgumentException("not an activity kind: " + kind);
    }

    /** Edits the course material, or the item and its section are live: same rule as the student's material. */
    private boolean visibleToCurrentUser(CourseView c, CourseItem i) {
        Instant now = Instant.now();
        return access.canEdit(c) || (section(i.getSectionId()).liveAt(now) && i.liveAt(now));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ActivityItemView> liveActivityItem(UUID courseId, UUID itemId, Instant at) {
        return liveActivityItem(courseId, itemId, at, ItemKind.FORUM);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ActivityItemView> liveActivityItem(UUID courseId, UUID itemId, Instant at, ItemKind kind) {
        requireActivityKind(kind);
        return items.findById(itemId).filter(i -> i.getKind() == kind && i.getCourseId().equals(courseId))
                .filter(i -> section(i.getSectionId()).liveAt(at) && i.liveAt(at))
                .map(i -> new ActivityItemView(i.getId(), i.getSectionId(), i.getTitle(), i.getStatus(), i.getPublishAt(), true));
    }

    @Override
    public void renameActivityItem(UUID courseId, UUID itemId, String title) {
        renameActivityItem(courseId, itemId, title, ItemKind.FORUM);
    }

    @Override
    public void renameActivityItem(UUID courseId, UUID itemId, String title, ItemKind kind) {
        requireActivityKind(kind);
        access.requireWrite(courseId);
        lockCourse(courseId);
        items.findById(itemId).filter(i -> i.getKind() == kind && i.getCourseId().equals(courseId))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND)).setTitle(requireTitle(title));
    }

    @Override
    @Transactional(readOnly = true)
    public List<VideoKnowledgeSummary> videoKnowledge(UUID courseId) {
        Map<UUID, CourseItem> byVideo = visibleVideoItems(access.requireView(courseId));
        Set<UUID> withKnowledge = knowledge.withKnowledge(byVideo.keySet());
        List<VideoKnowledgeSummary> out = new ArrayList<>();
        for (Map.Entry<UUID, CourseItem> e : byVideo.entrySet()) {
            if (!withKnowledge.contains(e.getKey())) continue;
            CourseItem i = e.getValue();
            knowledge.knowledge(e.getKey()).ifPresent(k -> {
                List<VideoKnowledgeSummary.Chapter> chapters = new ArrayList<>();
                if (k.chapters() != null) {
                    for (JsonNode c : k.chapters()) chapters.add(new VideoKnowledgeSummary.Chapter(c.path("title").asString(""), c.path("startSec").asDouble(0)));
                }
                String oneLine = k.summary() == null || !k.summary().path("oneLine").isString() ? null : k.summary().path("oneLine").asString();
                out.add(new VideoKnowledgeSummary(i.getId(), i.getTitle(), oneLine, chapters));
            });
        }
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public List<VideoChunkMatch> searchVideoChunks(UUID courseId, String modelId, float[] query, int limit) {
        Map<UUID, CourseItem> byVideo = visibleVideoItems(access.requireView(courseId));
        return searchHits(byVideo, modelId, query, Math.clamp(limit, 1, MAX_SEARCH_LIMIT)).stream()
                .map(h -> new VideoChunkMatch(h.itemId(), h.itemTitle(), h.chunkId(), h.kind(), h.chapter(), h.startSec(), h.endSec(), h.snippet(), h.score()))
                .toList();
    }

    /**
     * Signed posters of the course video service's videos, by item id, only for the items the asker sees (editors: all;
     * others: live section and item) and with the course visible (hidden → 404). It is kept apart from the material on purpose: the signed
     * token authorizes all of the video's resources (the original too), not just the poster. It is never logged.
     */
    @Transactional(readOnly = true)
    public Map<UUID, String> videoPosters(UUID courseId) {
        CourseView c = access.requireView(courseId);
        boolean editor = access.canEdit(c);
        Instant now = Instant.now();
        Map<UUID, Boolean> sectionLive = new HashMap<>();
        for (CourseSection s : sections.findByCourseIdOrderByPositionAsc(courseId)) sectionLive.put(s.getId(), s.liveAt(now));
        Map<UUID, List<UUID>> itemsByVideo = new LinkedHashMap<>();   // a video can be in several visible items: all of them get its poster
        for (CourseItem i : items.findByCourseIdOrderByPositionAsc(courseId)) {
            if (i.getKind() != ItemKind.VIDEO || i.getVideoId() == null) continue;
            if (!editor && !(sectionLive.getOrDefault(i.getSectionId(), false) && i.liveAt(now))) continue;
            itemsByVideo.computeIfAbsent(i.getVideoId(), k -> new ArrayList<>()).add(i.getId());
        }
        if (itemsByVideo.isEmpty()) return Map.of();
        Map<UUID, String> out = new LinkedHashMap<>();
        videos.posterUrls(itemsByVideo.keySet()).forEach((videoId, url) -> itemsByVideo.get(videoId).forEach(itemId -> out.put(itemId, url)));
        return out;
    }

    // ------------------------------------------------------------------ reads

    /**
     * Function: material
     *
     * Course material for the asker. Editors: everything (unless they ask for the student view). Others: only live sections and items.
     *
     * Parameters:
     *
     *    courseId    - Course (404 if hidden from the asker).
     *    studentView - Forces the student view for editors too.
     */
    @Transactional(readOnly = true)
    public CourseMaterialView material(UUID courseId, boolean studentView) {
        CourseView c = access.requireView(courseId);
        boolean editor = access.canEdit(c);
        return views.course(courseId, editor, sections.findByCourseIdOrderByPositionAsc(courseId),
                items.findByCourseIdOrderByPositionAsc(courseId), studentView || !editor, Instant.now());
    }

    // ------------------------------------------------------------------ sections

    public SectionView createSection(UUID courseId, String title, String summary) {
        access.requireWrite(courseId);
        lockCourse(courseId);
        int position = (int) sections.countByCourseId(courseId);
        CourseSection s = sections.save(new CourseSection(UUID.randomUUID(), courseId, requireTitle(title), summary, position));
        return views.section(s, List.of(), Instant.now());
    }

    public SectionView updateSection(UUID sectionId, String title, String summary) {
        CourseSection s = lockedEditableSection(sectionId);
        if (title != null) s.setTitle(requireTitle(title));
        if (summary != null) s.setSummary(summary);
        return views.section(s, items.findBySectionIdOrderByPositionAsc(sectionId), Instant.now());
    }

    public void deleteSection(UUID sectionId) {
        CourseSection s = lockedEditableSection(sectionId);
        for (CourseItem i : items.findBySectionIdOrderByPositionAsc(sectionId)) removeItem(i);
        sections.delete(s);
        sections.flush();
        applySectionPositions(sections.findByCourseIdOrderByPositionAsc(s.getCourseId()));
    }

    public SectionView moveSection(UUID sectionId, int position) {
        CourseSection s = lockedEditableSection(sectionId);
        List<CourseSection> list = new ArrayList<>(sections.findByCourseIdOrderByPositionAsc(s.getCourseId()));
        list.removeIf(x -> x.getId().equals(sectionId));
        list.add(Math.clamp(position, 0, list.size()), s);
        applySectionPositions(list);
        return views.section(s, items.findBySectionIdOrderByPositionAsc(sectionId), Instant.now());
    }

    // ------------------------------------------------------------------ items

    /** External link as a draft; the default title is the host. {@code block} null ⇒ RESOURCES. */
    public ItemView createLink(UUID sectionId, String title, String url, ItemBlock block) {
        URI uri = LinkPolicy.require(url);
        CourseSection s = lockedEditableSection(sectionId);
        String name = blank(title) ? uri.getHost() : title.strip();
        CourseItem i = items.save(CourseItem.link(UUID.randomUUID(), s.getCourseId(), s.getId(), truncate(name),
                nextItemPosition(s.getId()), uri.toString(), userId(), block));
        return views.item(i, s, Instant.now());
    }

    /** YouTube video as a draft. The default title is requested via oEmbed outside any transaction (≤ 3 s). */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ItemView createYouTube(UUID sectionId, String title, String url, ItemBlock block) {
        YouTubeLink link = videos.parseYouTube(url);
        tx.executeWithoutResult(st -> requireEditableSectionCourse(sectionId));          // permissions before going out to the network
        String name = blank(title) ? videos.youTubeTitle(link) : title.strip();
        UUID me = userId();
        return tx.execute(st -> {
            CourseSection s = lockedEditableSection(sectionId);
            VideoView v = videos.createYouTube(link, name, me);
            CourseItem i = items.save(CourseItem.video(UUID.randomUUID(), s.getCourseId(), s.getId(), truncate(name),
                    nextItemPosition(s.getId()), v.id(), me, block));
            return views.item(i, s, Instant.now());
        });
    }

    /** Rename (any type) or change the URL (LINK only). */
    public ItemView updateItem(UUID itemId, String title, String url) {
        CourseItem i = lockedEditableItem(itemId);
        if (title != null) i.setTitle(requireTitle(title));
        if (url != null) {
            if (i.getKind() != ItemKind.LINK) throw new DomainException(ErrorCode.VALIDATION);
            i.setLinkUrl(LinkPolicy.require(url).toString());
        }
        return views.item(i, section(i.getSectionId()), Instant.now());
    }

    public void deleteItem(UUID itemId) {
        CourseItem i = lockedEditableItem(itemId);
        UUID sectionId = i.getSectionId();
        removeItem(i);
        applyItemPositions(items.findBySectionIdOrderByPositionAsc(sectionId));
    }

    /**
     * Moves the item to {@code position} of a section of the same course (its own too) and, if {@code block} is not null, to that block
     * (null = keeps its own); renumbers source and destination.
     */
    public ItemView moveItem(UUID itemId, UUID targetSectionId, int position, ItemBlock block) {
        CourseItem i = lockedEditableItem(itemId);
        CourseSection target = sections.findById(targetSectionId).filter(x -> x.getCourseId().equals(i.getCourseId()))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        UUID from = i.getSectionId();
        if (!from.equals(targetSectionId)) {
            List<CourseItem> rest = new ArrayList<>(items.findBySectionIdOrderByPositionAsc(from));
            rest.removeIf(x -> x.getId().equals(itemId));
            applyItemPositions(rest);
        }
        List<CourseItem> dest = new ArrayList<>(items.findBySectionIdOrderByPositionAsc(targetSectionId));
        dest.removeIf(x -> x.getId().equals(itemId));
        i.moveTo(targetSectionId);
        if (block != null) i.setBlock(block);
        dest.add(Math.clamp(position, 0, dest.size()), i);
        applyItemPositions(dest);
        return views.item(i, target, Instant.now());
    }

    // ------------------------------------------------------------------ publication

    public SectionView setSectionPublication(UUID sectionId, PublicationStatus status, Instant publishAt) {
        CourseSection s = lockedEditableSection(sectionId);
        Instant now = Instant.now();
        switch (status) {
            case DRAFT -> s.unpublish();
            case PUBLISHED -> { if (s.getStatus() != PublicationStatus.PUBLISHED) s.publish(now); }
            case SCHEDULED -> s.schedule(future(publishAt, now));
        }
        return views.section(s, items.findBySectionIdOrderByPositionAsc(sectionId), now);
    }

    public ItemView setItemPublication(UUID itemId, PublicationStatus status, Instant publishAt) {
        CourseItem i = lockedEditableItem(itemId);
        i.setPublishWhenReady(false);   // a manual decision wins over the automatic one
        Instant now = Instant.now();
        switch (status) {
            case DRAFT -> i.unpublish();
            case PUBLISHED -> publishNow(i, now);
            case SCHEDULED -> i.schedule(future(publishAt, now));
        }
        return views.item(i, section(i.getSectionId()), now);
    }

    /**
     * Function: publishDue
     *
     * Materializes what was scheduled whose date has arrived (reading already treats it as published) and leaves {@code publish_at} as it was.
     * Each item emits {@link ItemPublished} only once: on becoming PUBLISHED it stops being a candidate.
     *
     * Decision book rule: each affected course is locked BEFORE loading its entities, so as not to overwrite a concurrent edit.
     * What belongs to a read-only course (closed term) is skipped and stays SCHEDULED: the first sweep after it reopens publishes it.
     *
     * Returns:
     *
     *    How many rows it changed.
     */
    public int publishDue(Instant now) {
        List<UUID> courseIds = jdbc.queryForList("""
                SELECT course_id FROM course_section WHERE status = 'SCHEDULED' AND publish_at <= ?
                UNION
                SELECT course_id FROM course_item WHERE status = 'SCHEDULED' AND publish_at <= ?
                ORDER BY 1""", UUID.class, Timestamp.from(now), Timestamp.from(now));
        Set<UUID> readOnly = access.readOnlyAmong(courseIds);
        courseIds.stream().filter(id -> !readOnly.contains(id)).forEach(this::lockCourse);
        int changed = 0;
        for (CourseSection s : sections.findByStatusAndPublishAtLessThanEqual(PublicationStatus.SCHEDULED, now)) {
            if (readOnly.contains(s.getCourseId())) continue;
            s.publish(s.getPublishAt());
            changed++;
        }
        for (CourseItem i : items.findByStatusAndPublishAtLessThanEqual(PublicationStatus.SCHEDULED, now)) {
            if (readOnly.contains(i.getCourseId())) continue;
            i.publish(i.getPublishAt());
            events.publishEvent(new ItemPublished(i.getCourseId(), i.getSectionId(), i.getId()));
            changed++;
        }
        return changed;
    }

    private static Instant future(Instant at, Instant now) {
        if (at == null || !at.isAfter(now)) throw new DomainException(ErrorCode.VALIDATION);
        return at;
    }

    // ------------------------------------------------------------------ files (R2, direct upload from the browser)

    /**
     * Function: requestFileUpload
     *
     * Checks permission, maximum size and quota, and signs the PUT. No byte passes through here. It locks nothing: the ticket only creates a
     * PENDING asset row (it touches no sections or items) and the quota here is an early check; the hard guarantee is at completion, under
     * {@link QuotaService#lockInstitution()}.
     */
    public UploadTicket requestFileUpload(UUID courseId, String filename, String contentType, long sizeBytes) {
        access.requireWrite(courseId);
        quotas.checkFileUpload(sizeBytes);
        return assets.requestUpload(new UploadRequest(filename, contentType, sizeBytes, UploadRequest.Visibility.PRIVATE,
                AssetPurpose.COURSE_MATERIAL), userId());
    }

    private record Attached(ItemView item, DomainException rejection) { }

    /**
     * Function: createFile
     *
     * Completes the upload (HEAD on S3 outside a transaction), checks the quota again with the file already READY and creates the item as a
     * draft. Lock order: course and then institution, both until the end of the transaction.
     *
     * If the quota does not fit, the file is deleted INSIDE that lock (so whoever is waiting no longer counts on it) and then
     * {@code QUOTA_EXCEEDED} is answered.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ItemView createFile(UUID sectionId, String title, UUID assetId, ItemBlock block) {
        if (assetId == null) throw new DomainException(ErrorCode.VALIDATION);
        UUID me = userId();
        tx.executeWithoutResult(st -> {
            requireEditableSectionCourse(sectionId);
            requireAttachableAsset(assetId, me);
        });
        AssetView ready = assets.complete(assetId);
        Attached result;
        try {
            result = tx.execute(st -> {
                CourseSection s = lockedEditableSection(sectionId);
                quotas.lockInstitution();
                requireAttachableAsset(assetId, me);      // before the quota: an already attached asset is not deleted (double submit)
                try {
                    quotas.checkAfterUpload(ready.sizeBytes());
                } catch (DomainException e) {
                    if (e.code() != ErrorCode.QUOTA_EXCEEDED) throw e;
                    assets.delete(assetId);
                    return new Attached(null, e);
                }
                String name = blank(title) ? titleFromFilename(ready.originalFilename()) : title.strip();
                CourseItem i = items.save(CourseItem.file(UUID.randomUUID(), s.getCourseId(), s.getId(), truncate(name),
                        nextItemPosition(s.getId()), assetId, me, block));
                return new Attached(views.item(i, s, Instant.now()), null);
            });
        } catch (RuntimeException e) {
            discardUnattached(assetId);       // the file is already READY and would count toward the quota with no item using it
            throw e;
        }
        if (result.rejection() != null) throw result.rejection();
        return result.item();
    }

    /** The asset must exist in this institution, be course material uploaded by whoever attaches it, and not already be in an item. */
    private void requireAttachableAsset(UUID assetId, UUID owner) {
        AssetView a = assets.find(assetId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!AssetPurpose.COURSE_MATERIAL.name().equals(a.purpose()) || !owner.equals(a.ownerUserId())) {
            throw new DomainException(ErrorCode.FORBIDDEN);
        }
        if (items.existsByAssetId(assetId)) throw new DomainException(ErrorCode.CONFLICT);
    }

    private void discardUnattached(UUID assetId) {
        try {
            tx.executeWithoutResult(st -> { if (!items.existsByAssetId(assetId)) assets.delete(assetId); });
        } catch (RuntimeException e) {
            // best effort: the original error is propagated, but a trace remains (the READY asset would keep counting toward the quota)
            log.warn("No se pudo descartar el asset {} sin ítem: {}", assetId, e.toString());
        }
    }

    /**
     * Function: fileUrl
     *
     * 10-minute signed URL, only through {@code Assets#downloadUrl} (SVG/HTML always as an attachment). Whoever does not edit only receives
     * the URL if section and item are live; otherwise 404 (it does not reveal its existence). The item belongs to the current institution
     * (tenant filter) and access is decided on ITS course, so a file from another course is never signed.
     */
    @Transactional(readOnly = true)
    public String fileUrl(UUID itemId, boolean inline) {
        CourseItem i = items.findById(itemId).filter(x -> x.getKind() == ItemKind.FILE)
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        CourseView c = access.requireView(i.getCourseId());
        if (!access.canEdit(c)) {
            Instant now = Instant.now();
            if (!section(i.getSectionId()).liveAt(now) || !i.liveAt(now)) throw new DomainException(ErrorCode.NOT_FOUND);
        }
        AssetView a = assets.find(i.getAssetId()).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!AssetPurpose.COURSE_MATERIAL.name().equals(a.purpose())) throw new DomainException(ErrorCode.NOT_FOUND);
        return assets.downloadUrl(a.id(), inline);
    }

    // ------------------------------------------------------------------ video (Bunny, direct TUS upload from the browser)

    record VisibleVideo(CourseItem item, VideoView video) { }

    /** Video item visible to the asker: requires a session and effective access; for whoever does not edit, only if section and item are live (otherwise 404). */
    private VisibleVideo visibleVideoItem(UUID itemId) {
        CourseItem i = items.findById(itemId).filter(x -> x.getKind() == ItemKind.VIDEO)
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        CourseView c = access.requireView(i.getCourseId());
        if (!access.canEdit(c)) {
            Instant now = Instant.now();
            if (!section(i.getSectionId()).liveAt(now) || !i.liveAt(now)) throw new DomainException(ErrorCode.NOT_FOUND);
        }
        VideoView v = videos.find(i.getVideoId()).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        return new VisibleVideo(i, v);
    }

    /**
     * Function: playback
     *
     * Playback URL with the same visibility rule for Bunny, YouTube and S3.
     */
    @Transactional(readOnly = true)
    public PlaybackView playback(UUID itemId) {
        VisibleVideo vv = visibleVideoItem(itemId);
        CourseItem i = vv.item();
        VideoView v = vv.video();
        if (v.provider() == MediaProvider.S3) {
            if (v.status() != VideoStatus.READY || v.assetId() == null) throw new DomainException(ErrorCode.VIDEO_NOT_READY);
            // ADR-0028 + edge delivery (spec 2026-10-14): Worker URL with an HMAC token if configured; otherwise a presigned GET
            // inline. The expiry comes from the same calculation as the token (app.storage.edge.ttl, 1 h by default).
            Assets.StreamUrl s = assets.streamUrl(v.assetId());
            return PlaybackView.file(s.url(), s.expiresAt());
        }
        return PlaybackView.iframe(videos.playbackUrl(i.getVideoId()));
    }

    /**
     * Report of an S3 playback (startup and stalls measured by the native player): only logging and counters, nothing in the
     * database. Same visibility as {@link #playback}; a video that is not S3 answers 404.
     */
    @Transactional(readOnly = true)
    public void reportPlayback(UUID itemId, int startupMs, int stalls, int playedSeconds) {
        VisibleVideo vv = visibleVideoItem(itemId);
        if (vv.video().provider() != MediaProvider.S3) throw new DomainException(ErrorCode.NOT_FOUND);
        String delivery = assets.edgeDeliveryActive() ? "edge" : "presigned";
        log.info("video.playback tenant={} item={} video={} delivery={} startupMs={} stalls={} playedSeconds={}",
                TenantContext.require(), itemId, vv.video().id(), delivery, startupMs, stalls, playedSeconds);
        meters.counter("video.playback.reports", "delivery", delivery).increment();
        meters.counter("video.playback.stalls", "delivery", delivery).increment(stalls);
        meters.summary("video.playback.startup.ms", "delivery", delivery).record(startupMs);
    }

    // ------------------------------------------------------------------ video knowledge (video service, spec VIDEO_SERVICE §3.9)

    /** Knowledge of the item's video, with the same visibility as {@link #playback}; 404 if the item has none. */
    @Transactional(readOnly = true)
    public VideoKnowledgeDto knowledge(UUID itemId) {
        VisibleVideo vv = visibleVideoItem(itemId);
        return knowledge.knowledge(vv.video().id()).map(VideoKnowledgeDto::of).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    /** Item title and the analysis Markdown. */
    public record KnowledgeMarkdown(String title, String markdown) { }

    /** Markdown of the item's video analysis, only for course editors (403 if they see the course; 404 if they do not even see it); 404 if the item does not exist or there is no Markdown. */
    @Transactional(readOnly = true)
    public KnowledgeMarkdown knowledgeMarkdown(UUID itemId) {
        CourseItem i = items.findById(itemId).filter(x -> x.getKind() == ItemKind.VIDEO && x.getVideoId() != null)
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!access.canEdit(access.requireView(i.getCourseId()))) throw new DomainException(ErrorCode.FORBIDDEN);   // hidden course → 404; visible without edit → 403
        return knowledge.markdown(i.getVideoId()).map(md -> new KnowledgeMarkdown(i.getTitle(), md))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    /**
     * Function: requestVideoTranscription
     *
     * Requests (or repeats, with {@code reanalyze}) the transcription of the item's video from the video service. Same authorization as
     * {@link #knowledgeMarkdown}: editors only (hidden course, 404; visible without edit, 403). It is not transactional: the HTTP call goes
     * outside a transaction and the write is done by {@code videos.requestAnalysis}. There is nothing to invalidate: the item is already published.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AnalysisRequested requestVideoTranscription(UUID itemId, boolean reanalyze) {
        UUID videoId = readTx.execute(st -> {
            CourseItem i = items.findById(itemId).filter(x -> x.getKind() == ItemKind.VIDEO && x.getVideoId() != null)
                    .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            CourseView c = access.requireView(i.getCourseId());
            if (!access.canEdit(c)) throw new DomainException(ErrorCode.FORBIDDEN);
            c.requireWritable();                                  // 409 after the permission check and before going out to the network
            return i.getVideoId();
        });
        // Transcription allowance (ADR-0101): the video's duration must fit in what is left of the month; it is added when requested.
        long seconds = videos.find(videoId).map(v -> v.durationSeconds() == null ? 0L : v.durationSeconds().longValue()).orElse(0L);
        entitlements.requireTranscription(seconds);
        AnalysisRequested requested = videos.requestAnalysis(videoId, reanalyze);
        usage.addTranscriptionSeconds(TenantContext.require(), seconds);
        return requested;
    }

    static final int MAX_SEARCH_QUERY = 200;
    static final int DEFAULT_SEARCH_LIMIT = 10;
    static final int MAX_SEARCH_LIMIT = 20;
    /** Maximum wait for a gateway slot: whoever is searching is waiting for the response. */
    static final Duration SEARCH_WAIT = Duration.ofSeconds(3);

    private record SearchScope(Map<UUID, CourseItem> byVideo, String q, int limit) { }

    private record QueryVector(String modelId, float[] vector) { }

    /**
     * Function: searchVideos
     *
     * Search by meaning over the course's videos visible to the asker (spec VIDEO_SERVICE §3.9), modeled on the forum's:
     * course access (404/403) and validation ({@code q} 1..200 characters with no control characters, {@code limit} 1..20; 422) in a
     * short read transaction; then, OUTSIDE any transaction, the plan gate, the AI state and a single {@code embed} of the query; finally
     * the SQL query in another read transaction.
     *
     * It is not transactional on purpose ({@code AiGateway#embed} throws inside one). With no videos with vectors, no plan with AI, with the
     * embeddings AI turned off or if it fails: 503 {@code VIDEO_SEARCH_NOT_READY}. Logs never carry the query or vectors.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public List<VideoSearchHit> searchVideos(UUID courseId, String q, Integer limit) {
        SearchScope scope = readTx.execute(st -> {
            CourseView c = access.requireView(courseId);
            String query = requireSearchQuery(q);
            int n = limit == null ? DEFAULT_SEARCH_LIMIT : limit;
            if (n < 1 || n > MAX_SEARCH_LIMIT) throw new DomainException(ErrorCode.VALIDATION);
            Map<UUID, CourseItem> byVideo = visibleVideoItems(c);
            // with no vector in the visible videos no embedding is spent
            if (byVideo.isEmpty() || !knowledge.hasAnyChunkVectors(byVideo.keySet())) throw new DomainException(ErrorCode.VIDEO_SEARCH_NOT_READY);
            return new SearchScope(byVideo, query, n);
        });
        if (!entitlements.current().aiEnabled()) throw new DomainException(ErrorCode.VIDEO_SEARCH_NOT_READY);   // like the forum's NOT_IN_PLAN
        QueryVector query = embedQuery(scope.q());
        if (query == null) throw new DomainException(ErrorCode.VIDEO_SEARCH_NOT_READY);
        usage.addAiCalls(TenantContext.require(), 1);   // one AI call per search (ADR-0101)
        return readTx.execute(st -> {
            List<VideoSearchHit> hits = searchHits(scope.byVideo(), query.modelId(), query.vector(), scope.limit());
            if (hits.isEmpty() && !knowledge.hasChunkVectors(scope.byVideo().keySet(), query.modelId(), query.vector().length)) {
                throw new DomainException(ErrorCode.VIDEO_SEARCH_NOT_READY);   // indexing has not yet run with the current model
            }
            return hits;
        });
    }

    static String requireSearchQuery(String raw) {
        String q = raw == null ? "" : raw.strip();
        if (q.isEmpty() || q.length() > MAX_SEARCH_QUERY) throw new DomainException(ErrorCode.VALIDATION);
        for (int i = 0; i < q.length(); i++) {
            if (Character.isISOControl(q.charAt(i))) throw new DomainException(ErrorCode.VALIDATION);
        }
        return q;
    }

    /**
     * Query vector (a single {@code embed} call, outside a transaction), or null if the embeddings AI is not active, fails or
     * responds with something unusable (no model, a different number of vectors, invalid dimensions or values, zero norm).
     */
    private QueryVector embedQuery(String q) {
        try {
            if (!ai.status().embedding()) return null;
            EmbeddingResponse r = ai.embed(new EmbeddingRequest(List.of(q), SEARCH_WAIT));
            if (r == null || r.modelId() == null || r.modelId().isBlank() || r.vectors() == null || r.vectors().size() != 1 || r.dimensions() <= 0) {
                log.info("Búsqueda en los vídeos: respuesta de embeddings inservible");
                return null;
            }
            float[] v = r.vectors().getFirst();
            if (v == null || v.length != r.dimensions()) return null;
            double sum = 0;
            for (float x : v) {
                if (!Float.isFinite(x)) return null;
                sum += (double) x * x;
            }
            return sum > 0 ? new QueryVector(r.modelId(), v) : null;
        } catch (DomainException e) {
            log.debug("Búsqueda en los vídeos no disponible: {}", e.code());
            return null;
        } catch (RuntimeException e) {
            log.info("Búsqueda en los vídeos no disponible: {}", e.getClass().getName());
            return null;
        }
    }

    /** Hits for the given videos, each with its item; similarity rounded to 3 decimals and clamped to [-1, 1]. */
    private List<VideoSearchHit> searchHits(Map<UUID, CourseItem> byVideo, String modelId, float[] query, int limit) {
        return knowledge.searchChunks(byVideo.keySet(), modelId, query, limit).stream().map(h -> {
            CourseItem i = byVideo.get(h.videoId());
            return new VideoSearchHit(i.getId(), i.getTitle(), h.chunkId(), h.kind(), h.chapter(), h.startSec(), h.endSec(), h.snippet(),
                    Math.round(Math.clamp(h.score(), -1.0, 1.0) * 1000) / 1000.0);
        }).toList();
    }

    /**
     * Video → VIDEO item of the course that the asker sees (editors: all; others: live section and item, like the student's
     * material), in material order; if a video is in several items, the first one.
     */
    private Map<UUID, CourseItem> visibleVideoItems(CourseView c) {
        boolean editor = access.canEdit(c);
        Instant now = Instant.now();
        Map<UUID, Boolean> sectionLive = new HashMap<>();
        for (CourseSection s : sections.findByCourseIdOrderByPositionAsc(c.id())) sectionLive.put(s.getId(), s.liveAt(now));
        Map<UUID, CourseItem> out = new LinkedHashMap<>();
        for (CourseItem i : items.findByCourseIdOrderByPositionAsc(c.id())) {
            if (i.getKind() != ItemKind.VIDEO || i.getVideoId() == null) continue;
            if (!editor && !(sectionLive.getOrDefault(i.getSectionId(), false) && i.liveAt(now))) continue;
            out.putIfAbsent(i.getVideoId(), i);
        }
        return out;
    }

    /**
     * Function: createVideoUpload
     *
     * Registration of an uploaded video. Sequence: permission, destination (S3, Bunny or the video service), quota (fast, no network), remote video (no
     * transaction), registration with the quota rechecked under lock (course and then institution), and a 24 h TUS signature (Bunny) or a
     * presigned PUT (video service).
     *
     * The remote video comes only from this same request (never from the client). If registration fails, the remote video is deleted (or
     * its deletion is queued in Bunny): neither reserved quota nor an orphan video is ever left. {@code durationSeconds} only travels to the video service.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public VideoUploadTicket createVideoUpload(UUID courseId, UUID sectionId, String title, String filename, long sizeBytes, String contentType,
                                               Integer durationSeconds, ItemBlock block) {
        String name = blank(title) ? titleFromFilename(filename) : truncate(title.strip());
        UUID me = userId();
        MediaProvider destination = tx.execute(st -> {
            UUID sectionCourse = sections.findCourseId(sectionId).filter(courseId::equals)
                    .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            access.requireWrite(sectionCourse);
            MediaProvider d = quotas.videoDestination();
            if (d == MediaProvider.S3) directVideoType(contentType);
            if (d == MediaProvider.VIDEO_SERVICE) videoContentTypeForService(contentType);
            quotas.checkVideoUpload(sizeBytes);
            return d;
        });
        if (destination == MediaProvider.S3) {
            return createS3VideoUpload(courseId, sectionId, name, filename, directVideoType(contentType), sizeBytes, me, block);
        }
        if (destination == MediaProvider.VIDEO_SERVICE) {
            return createServiceVideoUpload(courseId, sectionId, name, filename, videoContentTypeForService(contentType), sizeBytes,
                    durationSeconds, me, block);
        }
        RemoteVideo remote = videos.createRemote(name);
        Registered created;
        try {
            created = tx.execute(st -> {
                CourseSection s = lockedEditableSection(sectionId);
                if (!s.getCourseId().equals(courseId)) throw new DomainException(ErrorCode.NOT_FOUND);
                quotas.lockInstitution();
                quotas.checkVideoUpload(sizeBytes);
                VideoView v = videos.registerBunny(remote, name, sizeBytes, me);
                CourseItem i = items.save(CourseItem.video(UUID.randomUUID(), courseId, s.getId(), name, nextItemPosition(s.getId()), v.id(), me, block));
                return new Registered(i.getId(), v.id());
            });
        } catch (RuntimeException e) {
            discardRemote(remote, e);
            throw e;
        }
        return VideoUploadTicket.of(created.itemId(), videos.signUpload(created.videoId()));
    }

    private record Registered(UUID itemId, UUID videoId) { }

    /**
     * VIDEO_SERVICE path (spec §3.3.1): the ids of the video ({@code media_video.id} = remote {@code externalId}) and of the item are fixed before
     * creating the remote video (outside a transaction); then, a course → institution → row transaction rechecks the quota and registers the
     * video (CREATED, reserves what was declared) and the draft item. If it fails, a best-effort remote DELETE and the error is propagated.
     */
    private VideoUploadTicket createServiceVideoUpload(UUID courseId, UUID sectionId, String name, String filename, String contentType,
                                                       long sizeBytes, Integer durationSeconds, UUID me, ItemBlock block) {
        UUID videoId = UUID.randomUUID();
        UUID itemId = UUID.randomUUID();
        RemoteUpload remote = videos.createRemoteUpload(videoId, TenantContext.require(), itemId, name, filename, sizeBytes, contentType,
                durationSeconds);
        try {
            tx.executeWithoutResult(st -> {
                CourseSection s = lockedEditableSection(sectionId);
                if (!s.getCourseId().equals(courseId)) throw new DomainException(ErrorCode.NOT_FOUND);
                quotas.lockInstitution();
                quotas.checkVideoUpload(sizeBytes);
                VideoView v = videos.registerVideoService(videoId, remote, name, sizeBytes, me);
                items.save(CourseItem.video(itemId, courseId, s.getId(), name, nextItemPosition(s.getId()), v.id(), me, block));
            });
        } catch (RuntimeException e) {
            videos.discardRemoteUpload(remote);        // outside the already rolled-back transaction; never throws
            throw e;
        }
        return VideoUploadTicket.videoService(itemId, remote.externalId(), remote.grant());
    }

    /**
     * Type for the video service: lowercase and without parameters ("Video/MP4; codecs=…" → "video/mp4"), because it is signed in the PUT URL
     * and the browser must resend it identically. Any video format is valid (the service transcodes); if it does not fit, 422
     * VIDEO_FORMAT_UNSUPPORTED.
     */
    static String videoContentTypeForService(String contentType) {
        String t = contentType == null ? "" : contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        if (!SERVICE_VIDEO_TYPE.matcher(t).matches()) throw new DomainException(ErrorCode.VIDEO_FORMAT_UNSUPPORTED, t.isEmpty() ? "?" : t);
        return t;
    }

    /**
     * S3 path (ADR-0028), in a transaction with the course → institution order (R-B): PENDING asset (COURSE_VIDEO, private, 10-minute
     * PUT), CREATED video that reserves the quota and draft item. No byte passes through here.
     */
    private VideoUploadTicket createS3VideoUpload(UUID courseId, UUID sectionId, String name, String filename, String contentType,
                                                  long sizeBytes, UUID me, ItemBlock block) {
        return tx.execute(st -> {
            CourseSection s = lockedEditableSection(sectionId);
            if (!s.getCourseId().equals(courseId)) throw new DomainException(ErrorCode.NOT_FOUND);
            quotas.lockInstitution();
            quotas.checkVideoUpload(sizeBytes);
            UploadTicket upload = assets.requestUpload(new UploadRequest(filename, contentType, sizeBytes, UploadRequest.Visibility.PRIVATE,
                    AssetPurpose.COURSE_VIDEO), me);
            VideoView v = videos.registerS3(upload.assetId(), name, sizeBytes, me);
            CourseItem i = items.save(CourseItem.video(UUID.randomUUID(), courseId, s.getId(), name, nextItemPosition(s.getId()), v.id(), me, block));
            return VideoUploadTicket.s3(i.getId(), upload);
        });
    }

    /** Meetings spec §3.2: like {@link #createS3VideoUpload} but the asset is already READY, so the video is born ready (no ticket or PUT). */
    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public UUID publishRecording(UUID courseId, UUID sectionId, UUID assetId, String title, long sizeBytes, Integer durationSeconds, UUID createdBy) {
        return publishRecording(courseId, sectionId, assetId, title, sizeBytes, durationSeconds, createdBy, false);
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public UUID publishRecordingAsSystem(UUID courseId, UUID sectionId, UUID assetId, String title, long sizeBytes, Integer durationSeconds, UUID createdBy) {
        return publishRecording(courseId, sectionId, assetId, title, sizeBytes, durationSeconds, createdBy, true);
    }

    private UUID publishRecording(UUID courseId, UUID sectionId, UUID assetId, String title, long sizeBytes, Integer durationSeconds, UUID createdBy,
                                  boolean system) {
        String name = requireTitle(title);
        try {
            return tx.execute(st -> {
                // before asking for permissions: a section of another course is 404 for whoever cannot edit that course, without revealing that it exists
                if (!courseId.equals(sections.findCourseId(sectionId).orElse(null))) throw new DomainException(ErrorCode.NOT_FOUND);
                CourseSection s;
                if (system) {   // no user in session: there is no permission to check, only the term and the course lock
                    access.requireWritable(courseId);   // closed course: 409 and nothing is created (the caller leaves the recording ready)
                    lockCourse(courseId);
                    s = section(sectionId);
                } else {
                    s = lockedEditableSection(sectionId);
                }
                Optional<VideoView> existing = videos.findByAsset(assetId);
                if (existing.isPresent()) return publishedItemOf(existing.get().id(), courseId);   // retry after a crash: the same item
                assets.find(assetId).filter(a -> "READY".equals(a.status()) && AssetPurpose.COURSE_VIDEO.name().equals(a.purpose()))
                        .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
                quotas.lockInstitution();
                quotas.checkVideoUpload(sizeBytes);
                VideoView v = videos.registerS3(assetId, name, sizeBytes, createdBy);
                videos.markS3Ready(v.id(), sizeBytes, durationSeconds);   // the flush of its query carries the unique index media_video_asset_uq
                CourseItem item = items.save(CourseItem.video(UUID.randomUUID(), courseId, s.getId(), name, nextItemPosition(s.getId()), v.id(), createdBy, ItemBlock.LIVE));
                if (system) item.publish(Instant.now());
                return item.getId();
            });
        } catch (DataIntegrityViolationException e) {
            if (!String.valueOf(NestedExceptionUtils.getMostSpecificCause(e).getMessage()).contains("media_video_asset_uq")) throw e;
            throw new DomainException(ErrorCode.RECORDING_ALREADY_PUBLISHED);
        }
    }

    /** The course's item whose video is {@code videoId}; if the video belongs to another course (or none), RECORDING_ALREADY_PUBLISHED. */
    private UUID publishedItemOf(UUID videoId, UUID courseId) {
        return items.findByVideoId(videoId).stream().filter(i -> i.getCourseId().equals(courseId)).findFirst().map(CourseItem::getId)
                .orElseThrow(() -> new DomainException(ErrorCode.RECORDING_ALREADY_PUBLISHED));
    }

    /** MP4 or WebM (lowercase, without parameters); any other type, 422 VIDEO_FORMAT_UNSUPPORTED with the type in the message. */
    static String directVideoType(String contentType) {
        String t = contentType == null ? "" : contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);   // "video/mp4; codecs=…" is video/mp4
        if (!DIRECT_VIDEO_TYPES.contains(t)) throw new DomainException(ErrorCode.VIDEO_FORMAT_UNSUPPORTED, t.isEmpty() ? "?" : t);
        return t;
    }

    /**
     * Function: completeVideoUpload
     *
     * The browser finished the PUT: HEAD of the object outside a transaction (R-D; {@code Assets#complete} requires real existence, size and type
     * and deletes what does not fit), and then, with the course and institution locked (R-B), the video is READY at once and the quota
     * rechecked. If it no longer fits, the item, video and object are deleted and {@code QUOTA_EXCEEDED} is answered (like {@link #createFile}).
     * Idempotent if the video is already READY.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ItemView completeVideoUpload(UUID itemId, Integer durationSeconds) {
        VideoView pending = editableVideoOf(itemId, Set.of(MediaProvider.S3, MediaProvider.VIDEO_SERVICE));
        if (pending.provider() == MediaProvider.VIDEO_SERVICE) {
            // spec §3.3.3: POST …/upload/complete without a transaction; media applies the result under a row lock (like a re-read)
            VideoView applied = videos.completeVideoServiceUpload(pending.id(), durationSeconds);
            // Ruling R6 (spec §3.7): a video that is already READY is never cut off or deleted for exceeding the quota
            return checkedAfterUpload(itemId, null, applied.status() != VideoStatus.READY);
        }
        if (pending.status() != VideoStatus.READY) assets.complete(pending.assetId());
        return checkedAfterUpload(itemId, () -> {
            AssetView a = assets.find(pending.assetId()).filter(x -> "READY".equals(x.status()))
                    .orElseThrow(() -> new DomainException(ErrorCode.CONFLICT));
            videos.markS3Ready(pending.id(), a.sizeBytes(), durationSeconds);
        }, true);
    }

    /** Short read: edit permission on the item's course, video item and video from one of {@code providers} (otherwise 404). */
    private VideoView editableVideoOf(UUID itemId, Set<MediaProvider> providers) {
        return tx.execute(st -> {
            access.requireWrite(items.findCourseId(itemId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND)));
            CourseItem i = items.findById(itemId).filter(x -> x.getKind() == ItemKind.VIDEO)
                    .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            return videos.find(i.getVideoId()).filter(v -> providers.contains(v.provider()))
                    .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        });
    }

    /**
     * With the course and institution locked (R-B): {@code beforeCheck} (S3: READY with the real size) and quota rechecked. If it no longer
     * fits, the item, video and object are deleted (VIDEO_SERVICE: with its remote deletion queued) and QUOTA_EXCEEDED is answered (like
     * createFile). Without {@code checkQuota} (an already READY video service video, spec §3.7) only the item is returned.
     */
    private ItemView checkedAfterUpload(UUID itemId, Runnable beforeCheck, boolean checkQuota) {
        Attached result = tx.execute(st -> {
            CourseItem i = lockedEditableItem(itemId);
            quotas.lockInstitution();
            if (beforeCheck != null) beforeCheck.run();
            try {
                if (checkQuota) quotas.checkVideoAfterUpload();
            } catch (DomainException e) {
                if (e.code() != ErrorCode.QUOTA_EXCEEDED) throw e;
                UUID sectionId = i.getSectionId();
                removeItem(i);
                applyItemPositions(items.findBySectionIdOrderByPositionAsc(sectionId));
                return new Attached(null, e);
            }
            return new Attached(views.item(i, section(i.getSectionId()), Instant.now()), null);
        });
        if (result.rejection() != null) throw result.rejection();
        return result.item();
    }

    /**
     * "Publicar cuando esté listo" checkbox (spec §6), only for draft items (otherwise 409: the mark would be left dangling or a schedule
     * would be skipped). If the video is already ready it is published now (that is always the case with YouTube, which is born READY);
     * if it failed, 409. Turning it off is accepted in any state.
     */
    public ItemView setPublishWhenReady(UUID itemId, boolean enabled) {
        CourseItem i = lockedEditableItem(itemId);
        if (i.getKind() != ItemKind.VIDEO) throw new DomainException(ErrorCode.VALIDATION);
        if (enabled && i.getStatus() != PublicationStatus.DRAFT) throw new DomainException(ErrorCode.CONFLICT);
        VideoView v = videos.find(i.getVideoId()).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        Instant now = Instant.now();
        if (enabled && v.status() == VideoStatus.FAILED) throw new DomainException(ErrorCode.CONFLICT);
        if (enabled && v.status() == VideoStatus.READY) {
            publishNow(i, now);
            i.setPublishWhenReady(false);
        } else {
            i.setPublishWhenReady(enabled);
        }
        return views.item(i, section(i.getSectionId()), now);
    }

    /** Marks whether the item counts toward the course certificate (edit permission, then open course). A page never counts: 422. */
    public ItemView setRequiredForCertificate(UUID itemId, boolean required) {
        CourseItem i = lockedEditableItem(itemId);
        if (i.getKind() == ItemKind.PAGE) throw new DomainException(ErrorCode.VALIDATION);
        i.setRequiredForCertificate(required);
        return views.item(i, section(i.getSectionId()), Instant.now());
    }

    /**
     * A video became ready: the draft items that requested it are published, AFTER the commit that saved the state and in a new transaction
     * (R-C). That way the video row ({@code FOR UPDATE}) is never held while waiting for a course: the order is always course → video, as
     * when deleting an item. Equivalent to {@code @TransactionalEventListener(AFTER_COMMIT)} + {@code REQUIRES_NEW} (R-C'), but without
     * Spring Modulith's publication registry (its {@code event_publication} table does not exist in the schema: with a transactional listener the
     * video's commit would fail). Without active synchronization it is published right away.
     */
    @EventListener
    public void onVideoStatusChanged(VideoStatusChanged event) {
        if (event.status() != VideoStatus.READY) return;
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            publishWaitingItemsInNewTransaction(event.videoId());
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() { publishWaitingItemsInNewTransaction(event.videoId()); }
        });
    }

    private void publishWaitingItemsInNewTransaction(UUID videoId) {
        try {
            newTx.executeWithoutResult(st -> publishWaitingItems(videoId));
        } catch (RuntimeException e) {
            // the video's state is already saved; the item stays as a draft and the teacher can publish it by hand
            log.warn("No se pudieron publicar los ítems que esperaban al vídeo {}: {}", videoId, e.toString());
        }
    }

    /**
     * Locks each course (ordered) BEFORE loading its items and re-reads the mark: a concurrent manual decision wins. Items of a
     * read-only course are skipped: they stay as drafts with the mark set, and on reopening they are published by hand.
     */
    private void publishWaitingItems(UUID videoId) {
        List<UUID> courseIds = items.findCourseIdsByVideoId(videoId);
        Set<UUID> readOnly = access.readOnlyAmong(courseIds);
        courseIds.stream().filter(id -> !readOnly.contains(id)).forEach(this::lockCourse);
        Instant now = Instant.now();
        for (CourseItem i : items.findByVideoId(videoId)) {
            if (readOnly.contains(i.getCourseId())) continue;
            if (i.isPublishWhenReady() && i.getStatus() == PublicationStatus.DRAFT) {
                publishNow(i, now);
                i.setPublishWhenReady(false);
            }
        }
    }

    private void publishNow(CourseItem i, Instant now) {
        if (i.getStatus() == PublicationStatus.PUBLISHED) return;
        i.publish(now);
        events.publishEvent(new ItemPublished(i.getCourseId(), i.getSectionId(), i.getId()));
    }

    private void discardRemote(RemoteVideo remote, RuntimeException cause) {
        try {
            tx.executeWithoutResult(st -> videos.discardRemote(remote));
        } catch (RuntimeException e) {
            // best effort: the original error is propagated, but a trace remains (the video would remain in Bunny without a record)
            cause.addSuppressed(e);
            log.warn("No se pudo encolar el borrado del vídeo remoto {}: {}", remote.guid(), e.toString());
        }
    }

    public record CleanupResult(int staleVideos, int pendingAssets, int orphanAssets, int staleS3Videos) { }

    /**
     * Cleanup of what was abandoned (spec §5 and reserved point of Plan 1), in the current institution:
     * <ul>
     *   <li>Bunny videos still in CREATED/UPLOADING {@code staleUploadAge} after being created, with their item (the remote deletion
     *       goes to the queue, which only acts after the commit). Before deleting, each candidate is re-read in Bunny WITHOUT a transaction
     *       ({@link Videos#confirmAbandoned}, I-2): a restored backup or an upload that finished without notice is not lost; only what
     *       Bunny still sees as not uploaded or no longer knows (404) is deleted. Same with the video service (spec VIDEO_SERVICE §3.4):
     *       CREATED uploads or already FAILED ones due to an expired reservation that the service reports as {@code failed}/{@code deleted} or does not know. With
     *       no provider configured this phase is skipped (M-4);</li>
     *   <li>S3 videos still CREATED {@code orphanAge} after being created (upload never completed), with their item, their asset and their
     *       object; the PENDING sweep no longer touches COURSE_VIDEO;</li>
     *   <li>PENDING assets created more than {@code orphanAge} ago (the PUT signature lasts 10 min);</li>
     *   <li>READY course material completed more than {@code orphanAge} ago that no item uses (never another purpose).</li>
     * </ul>
     * Then, in a transaction with the institution's cleanup advisory lock (a single instance), rule R-B: the affected courses are locked,
     * ordered, BEFORE loading their items; then each video row (course → video order) only if it is still
     * abandoned, and the DELETE is conditional: a video whose upload finished in the meantime is kept with its item.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public CleanupResult cleanup(Instant now, Duration staleUploadAge, Duration orphanAge) {
        Set<UUID> abandoned = Set.of();
        if (videos.bunnyConfigured() || videos.videoServiceConfigured()) {
            List<UUID> stale = videos.staleUploads(now.minus(staleUploadAge));
            if (!stale.isEmpty()) abandoned = videos.confirmAbandoned(stale);          // GET to the provider, with no connection held
        }
        Set<UUID> confirmed = abandoned;
        return tx.execute(st -> {
            Boolean locked = jdbc.queryForObject(
                    "SELECT pg_try_advisory_xact_lock(hashtextextended('material-cleanup:' || coalesce(current_setting('app.tenant_id', true), ''), 0))",
                    Boolean.class);
            if (!Boolean.TRUE.equals(locked)) return new CleanupResult(0, 0, 0, 0);
            int staleVideos = confirmed.isEmpty() ? 0 : removeAbandonedVideos(confirmed);
            Instant orphanBefore = now.minus(orphanAge);
            int staleS3 = removeStaleS3Uploads(orphanBefore);           // before the PENDING sweep (FK NO ACTION)
            int pending = assets.deleteStalePending(orphanBefore);
            int orphans = 0;
            for (UUID assetId : assets.readyIdsCompletedBefore(AssetPurpose.COURSE_MATERIAL, orphanBefore)) {
                if (!items.existsByAssetId(assetId)) {
                    assets.delete(assetId);
                    orphans++;
                }
            }
            return new CleanupResult(staleVideos, pending, orphans, staleS3);
        });
    }

    /**
     * S3 uploads never completed ({@code orphanAge}, 24 h): item, video, PENDING asset and object (after the commit). R-B: courses
     * locked (ordered) before loading items; the state is re-read under the lock and what was completed in the meantime is kept.
     */
    private int removeStaleS3Uploads(Instant before) {
        List<UUID> stale = videos.staleS3Uploads(before);
        if (stale.isEmpty()) return 0;
        items.findCourseIdsByVideoIdIn(stale).forEach(this::lockCourse);
        int removed = 0;
        for (UUID videoId : stale) {
            VideoView v = videos.find(videoId).filter(x -> x.status() == VideoStatus.CREATED).orElse(null);
            if (v == null) continue;
            List<CourseItem> its = items.findByVideoId(videoId);
            for (CourseItem i : its) {
                UUID sectionId = i.getSectionId();
                removeItem(i);                                         // video and asset included
                applyItemPositions(items.findBySectionIdOrderByPositionAsc(sectionId));
            }
            if (its.isEmpty()) {
                videos.delete(videoId);
                if (v.assetId() != null) assets.delete(v.assetId());
            }
            removed++;
        }
        return removed;
    }

    private int removeAbandonedVideos(Set<UUID> confirmed) {
        items.findCourseIdsByVideoIdIn(new ArrayList<>(confirmed)).forEach(this::lockCourse);
        int removed = 0;
        for (UUID videoId : confirmed) {
            if (!videos.lockAbandoned(videoId)) continue;                                // the upload finished in the meantime
            for (CourseItem i : items.findByVideoId(videoId)) {
                UUID sectionId = i.getSectionId();
                removeItemRow(i);
                applyItemPositions(items.findBySectionIdOrderByPositionAsc(sectionId));
            }
            if (videos.deleteAbandoned(videoId)) removed++;
        }
        return removed;
    }

    /**
     * New signature to resume a pending upload: Bunny (the previous one expires at 24 h) or a new PUT URL of the video service (the
     * call goes without a transaction; 410 VIDEO_UPLOAD_EXPIRED / 409 VIDEO_UPLOAD_NOT_PENDING). 404 if the item is neither a Bunny video nor one of the
     * video service.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public VideoUploadTicket renewVideoUpload(UUID itemId) {
        VideoView v = editableVideoOf(itemId, Set.of(MediaProvider.BUNNY, MediaProvider.VIDEO_SERVICE, MediaProvider.S3));
        if (v.provider() == MediaProvider.VIDEO_SERVICE) {
            return VideoUploadTicket.videoService(itemId, v.externalId(), videos.renewVideoServiceUpload(v.id()));
        }
        return VideoUploadTicket.of(itemId, videos.signUpload(v.id()));   // S3: 404 (never signed)
    }

    /** The catalog warns before deleting the course: the S3 objects and the videos are deleted (the rows would fall by cascade). */
    @EventListener
    public void onCourseDeleted(CourseDeleted event) {
        lockCourse(event.courseId());
        for (CourseItem i : items.findByCourseIdOrderByPositionAsc(event.courseId())) removeItem(i);
        sections.deleteAll(sections.findByCourseIdOrderByPositionAsc(event.courseId()));
        sections.flush();
    }

    @Transactional(readOnly = true)
    public QuotaView courseQuota(UUID courseId) {
        access.requireEdit(courseId);
        return quotas.current();
    }

    // ------------------------------------------------------------------ helpers (also used by the following tasks)

    /**
     * Locks the course BEFORE loading the section: that way the position read is the current one after waiting for the lock (if loaded earlier,
     * the persistence context would keep a stale position and two sections could end up with the same one).
     */
    CourseSection lockedEditableSection(UUID sectionId) {
        UUID courseId = sections.findCourseId(sectionId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        access.requireWrite(courseId);
        lockCourse(courseId);
        return section(sectionId);
    }

    /** Like {@link #lockedEditableSection} but for items: the course lock precedes loading the entity (rule B3 / T8-I1). */
    CourseItem lockedEditableItem(UUID itemId) {
        UUID courseId = items.findCourseId(itemId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        access.requireWrite(courseId);
        lockCourse(courseId);
        return items.findById(itemId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    /** Checks (without loading the section) that it exists, that the user can edit its course and that the course accepts writes. */
    void requireEditableSectionCourse(UUID sectionId) {
        access.requireWrite(sections.findCourseId(sectionId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND)));
    }

    /** Isolation between institutions: {@code @TenantId} filters by the current institution, so a foreign section is 404. */
    CourseSection section(UUID sectionId) {
        return sections.findById(sectionId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    CourseSection editableSection(UUID sectionId) {
        CourseSection s = section(sectionId);
        access.requireWrite(s.getCourseId());
        return s;
    }

    /** Deletes the item and, afterwards, its file (S3 object after the commit) or its video. */
    void removeItem(CourseItem i) {
        events.publishEvent(new ItemDeleting(i.getCourseId(), i.getId(), i.getKind()));   // before the row's cascade
        items.delete(i);
        items.flush();
        if (i.getAssetId() != null && !items.existsByAssetId(i.getAssetId())) assets.delete(i.getAssetId());
        if (i.getVideoId() != null) {
            UUID videoAsset = videos.find(i.getVideoId()).map(VideoView::assetId).orElse(null);
            videos.delete(i.getVideoId());                       // S3: the row goes before its asset (FK NO ACTION)
            if (videoAsset != null) assets.delete(videoAsset);   // R2 object after the commit
        }
        events.publishEvent(new ItemDeleted(i.getCourseId(), i.getId(), i.getKind()));
    }

    /** Only the item's row (cleanup then deletes the video with a conditional DELETE). */
    private void removeItemRow(CourseItem i) {
        events.publishEvent(new ItemDeleting(i.getCourseId(), i.getId(), i.getKind()));
        items.delete(i);
        items.flush();
        events.publishEvent(new ItemDeleted(i.getCourseId(), i.getId(), i.getKind()));
    }

    void lockCourse(UUID courseId) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", (ResultSetExtractor<Void>) rs -> null, "material:" + courseId);
    }

    static void applySectionPositions(List<CourseSection> ordered) {
        for (int i = 0; i < ordered.size(); i++) if (ordered.get(i).getPosition() != i) ordered.get(i).setPosition(i);
    }

    static void applyItemPositions(List<CourseItem> ordered) {
        for (int i = 0; i < ordered.size(); i++) if (ordered.get(i).getPosition() != i) ordered.get(i).setPosition(i);
    }

    int nextItemPosition(UUID sectionId) { return (int) items.countBySectionId(sectionId); }

    static String requireTitle(String title) {
        if (title == null || title.isBlank()) throw new DomainException(ErrorCode.VALIDATION);
        return truncate(title.strip());
    }

    static boolean blank(String s) { return s == null || s.isBlank(); }

    /** Truncates by code points (MAX_TITLE real characters), without splitting a surrogate pair. */
    static String truncate(String s) {
        return s.codePointCount(0, s.length()) > MAX_TITLE ? s.substring(0, s.offsetByCodePoints(0, MAX_TITLE)) : s;
    }

    /**
     * "Clase_1-final.mp4" → "Clase 1 final" (same criterion as the frontend, {@code titleFromFilename} in lib/material/files.ts):
     * no extension, hyphens and underscores as spaces; if nothing is left (".pdf") the full original name is used.
     */
    static String titleFromFilename(String filename) {
        String stem = filename.replaceAll("\\.[^.]+$", "").replaceAll("[_-]+", " ").replaceAll("\\s+", " ").strip();
        return truncate(stem.isEmpty() ? filename : stem);
    }

    static UUID userId() { return AuthenticatedPrincipal.current().userId(); }
}
