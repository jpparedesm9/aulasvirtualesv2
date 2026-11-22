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
 * Secciones e ítems del material de un curso. Implementa {@link Materials} para los demás módulos.
 *
 * Toda operación que cambia posiciones toma antes un bloqueo asesor por curso: así dos reordenaciones simultáneas se serializan y las
 * posiciones quedan densas (0..n-1) sin chocar con el UNIQUE diferido.
 *
 * About:
 *
 *    - Las escrituras de usuario pasan por {@link MaterialAccess#requireWrite}: permiso {@code course:update} y después 409
 *      {@code COURSE_READ_ONLY} si el periodo está cerrado.
 *    - Lo que ve un estudiante es lo *vivo*: ítem y sección publicados, o programados con su fecha alcanzada ({@code Publication.live}).
 *    - Orden de bloqueos (evita interbloqueos): curso primero y después institución ({@link QuotaService#lockInstitution()}).
 *    - Los archivos y vídeos nunca pasan por el servidor: se suben por URL prefirmada y aquí solo se firma, se verifica y se registra.
 */
@Service
@Transactional
public class MaterialService implements Materials {

    private static final Logger log = LoggerFactory.getLogger(MaterialService.class);

    static final int MAX_TITLE = 255;
    /** Una clase dura más de 10 min: la URL del vídeo S3 vale 1 h y el reproductor pide otra si caduca. */
    /** Tipos que se suben directos a S3 (ADR-0028): los navegadores los reproducen sin codificar. */
    static final Set<String> DIRECT_VIDEO_TYPES = Set.of("video/mp4", "video/webm");
    /** Tipo que acepta (y firma en la URL) el servicio de vídeo: minúsculas y sin parámetros (spec VIDEO_SERVICE §2.2). */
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

    // ------------------------------------------------------------------ API del módulo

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
        // saveAndFlush: la fila existe ya en la transacción, así el módulo que la crea puede referenciarla (FK) por SQL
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

    /** Edita el material del curso, o el ítem y su sección están vivos: misma regla que el material del estudiante. */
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
     * Pósters firmados de los vídeos del servicio del curso, por id de ítem, solo de los ítems que quien pregunta ve (editores: todos;
     * resto: sección e ítem vivos) y con el curso visible (oculto → 404). Va aparte del material a propósito: el token firmado autoriza
     * todos los recursos del vídeo (también el original), no solo el póster. Nunca se registra.
     */
    @Transactional(readOnly = true)
    public Map<UUID, String> videoPosters(UUID courseId) {
        CourseView c = access.requireView(courseId);
        boolean editor = access.canEdit(c);
        Instant now = Instant.now();
        Map<UUID, Boolean> sectionLive = new HashMap<>();
        for (CourseSection s : sections.findByCourseIdOrderByPositionAsc(courseId)) sectionLive.put(s.getId(), s.liveAt(now));
        Map<UUID, List<UUID>> itemsByVideo = new LinkedHashMap<>();   // un vídeo puede estar en varios ítems visibles: todos reciben su póster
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

    // ------------------------------------------------------------------ lectura

    /**
     * Function: material
     *
     * Material del curso para quien pregunta. Editores: todo (salvo que pidan la vista de estudiante). Resto: solo secciones e ítems vivos.
     *
     * Parameters:
     *
     *    courseId    - Curso (404 si está oculto para quien pregunta).
     *    studentView - Fuerza la vista de estudiante también a los editores.
     */
    @Transactional(readOnly = true)
    public CourseMaterialView material(UUID courseId, boolean studentView) {
        CourseView c = access.requireView(courseId);
        boolean editor = access.canEdit(c);
        return views.course(courseId, editor, sections.findByCourseIdOrderByPositionAsc(courseId),
                items.findByCourseIdOrderByPositionAsc(courseId), studentView || !editor, Instant.now());
    }

    // ------------------------------------------------------------------ secciones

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

    // ------------------------------------------------------------------ ítems

    /** Enlace externo en borrador; el título por defecto es el host. {@code block} nulo ⇒ RESOURCES. */
    public ItemView createLink(UUID sectionId, String title, String url, ItemBlock block) {
        URI uri = LinkPolicy.require(url);
        CourseSection s = lockedEditableSection(sectionId);
        String name = blank(title) ? uri.getHost() : title.strip();
        CourseItem i = items.save(CourseItem.link(UUID.randomUUID(), s.getCourseId(), s.getId(), truncate(name),
                nextItemPosition(s.getId()), uri.toString(), userId(), block));
        return views.item(i, s, Instant.now());
    }

    /** Vídeo de YouTube en borrador. El título por defecto se pide por oEmbed fuera de toda transacción (≤ 3 s). */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ItemView createYouTube(UUID sectionId, String title, String url, ItemBlock block) {
        YouTubeLink link = videos.parseYouTube(url);
        tx.executeWithoutResult(st -> requireEditableSectionCourse(sectionId));          // permisos antes de salir a la red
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

    /** Renombrar (cualquier tipo) o cambiar la URL (solo LINK). */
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
     * Mueve el ítem a {@code position} de una sección del mismo curso (también la propia) y, si {@code block} no es nulo, a ese apartado
     * (nulo = conserva el suyo); renumera origen y destino.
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

    // ------------------------------------------------------------------ publicación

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
        i.setPublishWhenReady(false);   // una decisión manual gana a la automática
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
     * Materializa lo programado cuya fecha llegó (la lectura ya lo trata como publicado) y deja {@code publish_at} como estaba. Cada ítem
     * emite {@link ItemPublished} una sola vez: al pasar a PUBLISHED deja de ser candidato.
     *
     * Regla del libro de decisiones: se bloquea cada curso afectado ANTES de cargar sus entidades, para no pisar a una edición concurrente.
     * Lo de un curso de solo lectura (periodo cerrado) se salta y sigue SCHEDULED: el primer repaso tras reabrir lo publica.
     *
     * Returns:
     *
     *    Cuántas filas cambió.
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

    // ------------------------------------------------------------------ archivos (R2, subida directa del navegador)

    /**
     * Function: requestFileUpload
     *
     * Comprueba permiso, tamaño máximo y cuota, y firma el PUT. Ningún byte pasa por aquí. No bloquea nada: el ticket solo crea una fila de
     * asset PENDING (no toca secciones ni ítems) y la cuota es aquí una comprobación temprana; la garantía dura está al completar, bajo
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
     * Completa la subida (HEAD en S3 fuera de transacción), vuelve a comprobar la cuota con el archivo ya READY y crea el ítem en
     * borrador. Orden de bloqueos: curso y después institución, ambos hasta el final de la transacción.
     *
     * Si la cuota no cabe, el archivo se borra DENTRO de ese bloqueo (así quien espera ya no cuenta con él) y luego se responde
     * {@code QUOTA_EXCEEDED}.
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
                requireAttachableAsset(assetId, me);      // antes de la cuota: no se borra un asset ya adjunto (doble envío)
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
            discardUnattached(assetId);       // el archivo ya es READY y contaría en la cuota sin ningún ítem que lo use
            throw e;
        }
        if (result.rejection() != null) throw result.rejection();
        return result.item();
    }

    /** El asset debe existir en esta institución, ser material de curso subido por quien lo adjunta y no estar ya en un ítem. */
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
            // de mejor esfuerzo: se propaga el error original, pero queda rastro (el asset READY seguiría contando en la cuota)
            log.warn("No se pudo descartar el asset {} sin ítem: {}", assetId, e.toString());
        }
    }

    /**
     * Function: fileUrl
     *
     * URL firmada de 10 min, solo mediante {@code Assets#downloadUrl} (SVG/HTML siempre como adjunto). Quien no edita solo recibe la URL si
     * sección e ítem están vivos; si no, 404 (no revela su existencia). El ítem pertenece a la institución actual (filtro de tenant) y el
     * acceso se decide sobre SU curso, así que nunca se firma el archivo de otro curso.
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

    // ------------------------------------------------------------------ vídeo (Bunny, subida TUS directa del navegador)

    record VisibleVideo(CourseItem item, VideoView video) { }

    /** Ítem de vídeo visible para quien pregunta: exige sesión y acceso efectivo; a quien no edita solo si sección e ítem están vivos (si no, 404). */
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
     * URL de reproducción con la misma regla de visibilidad para Bunny, YouTube y S3.
     */
    @Transactional(readOnly = true)
    public PlaybackView playback(UUID itemId) {
        VisibleVideo vv = visibleVideoItem(itemId);
        CourseItem i = vv.item();
        VideoView v = vv.video();
        if (v.provider() == MediaProvider.S3) {
            if (v.status() != VideoStatus.READY || v.assetId() == null) throw new DomainException(ErrorCode.VIDEO_NOT_READY);
            // ADR-0028 + entrega por el borde (spec 2026-10-14): URL del Worker con token HMAC si está configurado; si no, GET prefirmado
            // inline. La caducidad sale del mismo cálculo que el token (app.storage.edge.ttl, 1 h por omisión).
            Assets.StreamUrl s = assets.streamUrl(v.assetId());
            return PlaybackView.file(s.url(), s.expiresAt());
        }
        return PlaybackView.iframe(videos.playbackUrl(i.getVideoId()));
    }

    /**
     * Informe de una reproducción S3 (arranque y cortes medidos por el reproductor nativo): solo registro y contadores, nada en la
     * base de datos. Misma visibilidad que {@link #playback}; un vídeo que no es S3 responde 404.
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

    // ------------------------------------------------------------------ conocimiento del vídeo (servicio de vídeo, spec VIDEO_SERVICE §3.9)

    /** Conocimiento del vídeo del ítem, con la misma visibilidad que {@link #playback}; 404 si el ítem no lo tiene. */
    @Transactional(readOnly = true)
    public VideoKnowledgeDto knowledge(UUID itemId) {
        VisibleVideo vv = visibleVideoItem(itemId);
        return knowledge.knowledge(vv.video().id()).map(VideoKnowledgeDto::of).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    /** Título del ítem y Markdown del análisis. */
    public record KnowledgeMarkdown(String title, String markdown) { }

    /** Markdown del análisis del vídeo del ítem, solo para editores del curso (403 si ve el curso; 404 si ni lo ve); 404 si no existe el ítem o no hay Markdown. */
    @Transactional(readOnly = true)
    public KnowledgeMarkdown knowledgeMarkdown(UUID itemId) {
        CourseItem i = items.findById(itemId).filter(x -> x.getKind() == ItemKind.VIDEO && x.getVideoId() != null)
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!access.canEdit(access.requireView(i.getCourseId()))) throw new DomainException(ErrorCode.FORBIDDEN);   // curso oculto → 404; visible sin edición → 403
        return knowledge.markdown(i.getVideoId()).map(md -> new KnowledgeMarkdown(i.getTitle(), md))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    /**
     * Function: requestVideoTranscription
     *
     * Pide (o repite, con {@code reanalyze}) la transcripción del vídeo del ítem al servicio de vídeo. Misma autorización que
     * {@link #knowledgeMarkdown}: solo editores (curso oculto, 404; visible sin edición, 403). No es transaccional: la llamada HTTP va
     * fuera de transacción y la escritura la hace {@code videos.requestAnalysis}. No hay nada que invalidar: el ítem ya está publicado.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AnalysisRequested requestVideoTranscription(UUID itemId, boolean reanalyze) {
        UUID videoId = readTx.execute(st -> {
            CourseItem i = items.findById(itemId).filter(x -> x.getKind() == ItemKind.VIDEO && x.getVideoId() != null)
                    .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            CourseView c = access.requireView(i.getCourseId());
            if (!access.canEdit(c)) throw new DomainException(ErrorCode.FORBIDDEN);
            c.requireWritable();                                  // 409 tras el permiso y antes de salir a la red
            return i.getVideoId();
        });
        // Cupo de transcripción (ADR-0101): la duración del vídeo debe caber en lo que queda del mes; se suma al pedirla.
        long seconds = videos.find(videoId).map(v -> v.durationSeconds() == null ? 0L : v.durationSeconds().longValue()).orElse(0L);
        entitlements.requireTranscription(seconds);
        AnalysisRequested requested = videos.requestAnalysis(videoId, reanalyze);
        usage.addTranscriptionSeconds(TenantContext.require(), seconds);
        return requested;
    }

    static final int MAX_SEARCH_QUERY = 200;
    static final int DEFAULT_SEARCH_LIMIT = 10;
    static final int MAX_SEARCH_LIMIT = 20;
    /** Espera máxima por cupo del gateway: quien busca está esperando la respuesta. */
    static final Duration SEARCH_WAIT = Duration.ofSeconds(3);

    private record SearchScope(Map<UUID, CourseItem> byVideo, String q, int limit) { }

    private record QueryVector(String modelId, float[] vector) { }

    /**
     * Function: searchVideos
     *
     * Búsqueda por significado en los vídeos del curso visibles para quien pregunta (spec VIDEO_SERVICE §3.9), calcada de la del foro:
     * acceso al curso (404/403) y validación ({@code q} 1..200 caracteres sin caracteres de control, {@code limit} 1..20; 422) en una
     * transacción corta de lectura; después, FUERA de toda transacción, la puerta del plan, el estado de la IA y un único {@code embed} de
     * la consulta; por último la consulta SQL en otra transacción de lectura.
     *
     * No es transaccional a propósito ({@code AiGateway#embed} lanza dentro de una). Sin vídeos con vectores, sin plan con IA, con la IA de
     * embeddings apagada o si falla: 503 {@code VIDEO_SEARCH_NOT_READY}. Los registros nunca llevan la consulta ni vectores.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public List<VideoSearchHit> searchVideos(UUID courseId, String q, Integer limit) {
        SearchScope scope = readTx.execute(st -> {
            CourseView c = access.requireView(courseId);
            String query = requireSearchQuery(q);
            int n = limit == null ? DEFAULT_SEARCH_LIMIT : limit;
            if (n < 1 || n > MAX_SEARCH_LIMIT) throw new DomainException(ErrorCode.VALIDATION);
            Map<UUID, CourseItem> byVideo = visibleVideoItems(c);
            // sin ningún vector en los vídeos visibles no se gasta embedding
            if (byVideo.isEmpty() || !knowledge.hasAnyChunkVectors(byVideo.keySet())) throw new DomainException(ErrorCode.VIDEO_SEARCH_NOT_READY);
            return new SearchScope(byVideo, query, n);
        });
        if (!entitlements.current().aiEnabled()) throw new DomainException(ErrorCode.VIDEO_SEARCH_NOT_READY);   // como NOT_IN_PLAN del foro
        QueryVector query = embedQuery(scope.q());
        if (query == null) throw new DomainException(ErrorCode.VIDEO_SEARCH_NOT_READY);
        usage.addAiCalls(TenantContext.require(), 1);   // una consulta de IA por búsqueda (ADR-0101)
        return readTx.execute(st -> {
            List<VideoSearchHit> hits = searchHits(scope.byVideo(), query.modelId(), query.vector(), scope.limit());
            if (hits.isEmpty() && !knowledge.hasChunkVectors(scope.byVideo().keySet(), query.modelId(), query.vector().length)) {
                throw new DomainException(ErrorCode.VIDEO_SEARCH_NOT_READY);   // el indexado aún no pasó con el modelo actual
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
     * Vector de la consulta (una sola llamada a {@code embed}, fuera de transacción), o null si la IA de embeddings no está activa, falla o
     * responde algo inservible (sin modelo, otro número de vectores, dimensiones o valores no válidos, norma cero).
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

    /** Aciertos de los vídeos dados, cada uno con su ítem; parecido redondeado a 3 decimales y acotado a [-1, 1]. */
    private List<VideoSearchHit> searchHits(Map<UUID, CourseItem> byVideo, String modelId, float[] query, int limit) {
        return knowledge.searchChunks(byVideo.keySet(), modelId, query, limit).stream().map(h -> {
            CourseItem i = byVideo.get(h.videoId());
            return new VideoSearchHit(i.getId(), i.getTitle(), h.chunkId(), h.kind(), h.chapter(), h.startSec(), h.endSec(), h.snippet(),
                    Math.round(Math.clamp(h.score(), -1.0, 1.0) * 1000) / 1000.0);
        }).toList();
    }

    /**
     * Vídeo → ítem VIDEO del curso que quien pregunta ve (editores: todos; resto: sección e ítem vivos, como el material del
     * estudiante), en el orden del material; si un vídeo está en varios ítems, el primero.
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
     * Alta de un vídeo subido. Secuencia: permiso, destino (S3, Bunny o el servicio de vídeo), cuota (rápido, sin red), vídeo remoto (sin
     * transacción), registro con la cuota recomprobada bajo bloqueo (curso y después institución), y firma TUS de 24 h (Bunny) o PUT
     * prefirmado (servicio de vídeo).
     *
     * El vídeo remoto sale solo de esta misma petición (nunca del cliente). Si el registro falla, el vídeo remoto se borra (o se encola su
     * borrado en Bunny): nunca queda cuota reservada ni un vídeo huérfano. {@code durationSeconds} solo viaja al servicio de vídeo.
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
     * Camino VIDEO_SERVICE (spec §3.3.1): los ids del vídeo ({@code media_video.id} = {@code externalId} remoto) y del ítem se fijan antes de
     * crear el vídeo remoto (fuera de transacción); después, una transacción curso → institución → fila recomprueba la cuota y registra
     * vídeo (CREATED, reserva lo declarado) e ítem en borrador. Si falla, DELETE remoto de mejor esfuerzo y se propaga el error.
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
            videos.discardRemoteUpload(remote);        // fuera de la transacción ya revertida; nunca lanza
            throw e;
        }
        return VideoUploadTicket.videoService(itemId, remote.externalId(), remote.grant());
    }

    /**
     * Tipo para el servicio de vídeo: en minúsculas y sin parámetros («Video/MP4; codecs=…» → «video/mp4»), porque se firma en la URL del PUT
     * y el navegador debe reenviarlo idéntico. Cualquier formato de vídeo vale (el servicio transcodifica); si no encaja, 422
     * VIDEO_FORMAT_UNSUPPORTED.
     */
    static String videoContentTypeForService(String contentType) {
        String t = contentType == null ? "" : contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        if (!SERVICE_VIDEO_TYPE.matcher(t).matches()) throw new DomainException(ErrorCode.VIDEO_FORMAT_UNSUPPORTED, t.isEmpty() ? "?" : t);
        return t;
    }

    /**
     * Camino S3 (ADR-0028), en una transacción con el orden curso → institución (R-B): asset PENDING (COURSE_VIDEO, privado, PUT de
     * 10 min), vídeo CREATED que reserva la cuota e ítem en borrador. Ningún byte pasa por aquí.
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

    /** Spec reuniones §3.2: como {@link #createS3VideoUpload} pero el asset ya está READY, así que el vídeo nace listo (sin ticket ni PUT). */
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
                // antes de pedir permisos: una sección de otro curso es 404 para quien no puede editar aquel curso, sin delatar que existe
                if (!courseId.equals(sections.findCourseId(sectionId).orElse(null))) throw new DomainException(ErrorCode.NOT_FOUND);
                CourseSection s;
                if (system) {   // sin usuario en sesión: no hay permiso que comprobar, solo el periodo y el bloqueo del curso
                    access.requireWritable(courseId);   // curso cerrado: 409 y no se crea nada (quien llama deja la grabación lista)
                    lockCourse(courseId);
                    s = section(sectionId);
                } else {
                    s = lockedEditableSection(sectionId);
                }
                Optional<VideoView> existing = videos.findByAsset(assetId);
                if (existing.isPresent()) return publishedItemOf(existing.get().id(), courseId);   // reintento tras una caída: el mismo ítem
                assets.find(assetId).filter(a -> "READY".equals(a.status()) && AssetPurpose.COURSE_VIDEO.name().equals(a.purpose()))
                        .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
                quotas.lockInstitution();
                quotas.checkVideoUpload(sizeBytes);
                VideoView v = videos.registerS3(assetId, name, sizeBytes, createdBy);
                videos.markS3Ready(v.id(), sizeBytes, durationSeconds);   // el flush de su consulta lleva el índice único media_video_asset_uq
                CourseItem item = items.save(CourseItem.video(UUID.randomUUID(), courseId, s.getId(), name, nextItemPosition(s.getId()), v.id(), createdBy, ItemBlock.LIVE));
                if (system) item.publish(Instant.now());
                return item.getId();
            });
        } catch (DataIntegrityViolationException e) {
            if (!String.valueOf(NestedExceptionUtils.getMostSpecificCause(e).getMessage()).contains("media_video_asset_uq")) throw e;
            throw new DomainException(ErrorCode.RECORDING_ALREADY_PUBLISHED);
        }
    }

    /** El ítem del curso cuyo vídeo es {@code videoId}; si el vídeo es de otro curso (o de ninguno), RECORDING_ALREADY_PUBLISHED. */
    private UUID publishedItemOf(UUID videoId, UUID courseId) {
        return items.findByVideoId(videoId).stream().filter(i -> i.getCourseId().equals(courseId)).findFirst().map(CourseItem::getId)
                .orElseThrow(() -> new DomainException(ErrorCode.RECORDING_ALREADY_PUBLISHED));
    }

    /** MP4 o WebM (en minúsculas, sin parámetros); cualquier otro tipo, 422 VIDEO_FORMAT_UNSUPPORTED con el tipo en el mensaje. */
    static String directVideoType(String contentType) {
        String t = contentType == null ? "" : contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);   // «video/mp4; codecs=…» es video/mp4
        if (!DIRECT_VIDEO_TYPES.contains(t)) throw new DomainException(ErrorCode.VIDEO_FORMAT_UNSUPPORTED, t.isEmpty() ? "?" : t);
        return t;
    }

    /**
     * Function: completeVideoUpload
     *
     * El navegador terminó el PUT: HEAD del objeto fuera de transacción (R-D; {@code Assets#complete} exige existencia, tamaño y tipo
     * reales y borra lo que no encaja), y después, con el curso y la institución bloqueados (R-B), vídeo READY al instante y cuota
     * recomprobada. Si ya no cabe, se borran ítem, vídeo y objeto y se responde {@code QUOTA_EXCEEDED} (como {@link #createFile}).
     * Idempotente si el vídeo ya está READY.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ItemView completeVideoUpload(UUID itemId, Integer durationSeconds) {
        VideoView pending = editableVideoOf(itemId, Set.of(MediaProvider.S3, MediaProvider.VIDEO_SERVICE));
        if (pending.provider() == MediaProvider.VIDEO_SERVICE) {
            // spec §3.3.3: POST …/upload/complete sin transacción; media aplica el resultado bajo bloqueo de la fila (como una relectura)
            VideoView applied = videos.completeVideoServiceUpload(pending.id(), durationSeconds);
            // Ruling R6 (spec §3.7): un vídeo que ya está READY nunca se corta ni se borra por exceso de cuota
            return checkedAfterUpload(itemId, null, applied.status() != VideoStatus.READY);
        }
        if (pending.status() != VideoStatus.READY) assets.complete(pending.assetId());
        return checkedAfterUpload(itemId, () -> {
            AssetView a = assets.find(pending.assetId()).filter(x -> "READY".equals(x.status()))
                    .orElseThrow(() -> new DomainException(ErrorCode.CONFLICT));
            videos.markS3Ready(pending.id(), a.sizeBytes(), durationSeconds);
        }, true);
    }

    /** Lectura corta: permiso de edición sobre el curso del ítem, ítem de vídeo y vídeo de uno de {@code providers} (si no, 404). */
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
     * Con el curso y la institución bloqueados (R-B): {@code beforeCheck} (S3: READY con el tamaño real) y cuota recomprobada. Si ya no
     * cabe, se borran ítem, vídeo y objeto (VIDEO_SERVICE: con su borrado remoto encolado) y se responde QUOTA_EXCEEDED (como
     * createFile). Sin {@code checkQuota} (un vídeo del servicio ya READY, spec §3.7) solo se devuelve el ítem.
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
     * Casilla «Publicar cuando esté listo» (spec §6), solo para ítems en borrador (si no, 409: la marca quedaría colgada o se
     * saltaría una programación). Si el vídeo ya está listo se publica ahora (así ocurre siempre con YouTube, que nace READY);
     * si falló, 409. Desactivarla se acepta en cualquier estado.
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

    /** Marca si el ítem cuenta para el certificado del curso (permiso de edición, luego curso abierto). Una página nunca cuenta: 422. */
    public ItemView setRequiredForCertificate(UUID itemId, boolean required) {
        CourseItem i = lockedEditableItem(itemId);
        if (i.getKind() == ItemKind.PAGE) throw new DomainException(ErrorCode.VALIDATION);
        i.setRequiredForCertificate(required);
        return views.item(i, section(i.getSectionId()), Instant.now());
    }

    /**
     * Un vídeo quedó listo: se publican, TRAS el commit que guardó el estado y en una transacción nueva, los ítems en borrador que
     * lo pidieron (R-C). Así nunca se retiene la fila del vídeo ({@code FOR UPDATE}) mientras se espera un curso: el orden es
     * siempre curso → vídeo, como al borrar un ítem. Equivale a {@code @TransactionalEventListener(AFTER_COMMIT)} +
     * {@code REQUIRES_NEW} (R-C'), pero sin el registro de publicaciones de Spring Modulith (su tabla {@code event_publication} no
     * existe en el esquema: con un listener transaccional el commit del vídeo fallaría). Sin sincronización activa se publica ya.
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
            // el estado del vídeo ya está guardado; el ítem queda en borrador y el docente puede publicarlo a mano
            log.warn("No se pudieron publicar los ítems que esperaban al vídeo {}: {}", videoId, e.toString());
        }
    }

    /**
     * Bloquea cada curso (ordenados) ANTES de cargar sus ítems y relee la marca: una decisión manual concurrente gana. Los ítems de un
     * curso de solo lectura se saltan: siguen en borrador con la marca puesta, y al reabrir se publican a mano.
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
            // de mejor esfuerzo: se propaga el error original, pero queda rastro (el vídeo seguiría en Bunny sin registro)
            cause.addSuppressed(e);
            log.warn("No se pudo encolar el borrado del vídeo remoto {}: {}", remote.guid(), e.toString());
        }
    }

    public record CleanupResult(int staleVideos, int pendingAssets, int orphanAssets, int staleS3Videos) { }

    /**
     * Limpieza de lo abandonado (spec §5 y punto reservado del Plan 1), en la institución actual:
     * <ul>
     *   <li>vídeos de Bunny que siguen en CREATED/UPLOADING {@code staleUploadAge} después de crearse, con su ítem (el borrado
     *       remoto va a la cola, que solo actúa tras el commit). Antes de borrar se relee cada candidato en Bunny SIN transacción
     *       ({@link Videos#confirmAbandoned}, I-2): un respaldo restaurado o una subida que terminó sin aviso no se pierden; solo se
     *       borra lo que Bunny sigue viendo sin subir o ya no conoce (404). Igual con el servicio de vídeo (spec VIDEO_SERVICE §3.4):
     *       subidas CREATED o ya FAILED por reserva caducada que el servicio da por {@code failed}/{@code deleted} o no conoce. Sin
     *       ningún proveedor configurado esta fase se salta (M-4);</li>
     *   <li>vídeos S3 que siguen CREATED {@code orphanAge} después de crearse (subida nunca completada), con su ítem, su asset y su
     *       objeto; el barrido de PENDING ya no toca COURSE_VIDEO;</li>
     *   <li>assets PENDING creados hace más de {@code orphanAge} (la firma del PUT dura 10 min);</li>
     *   <li>material de curso READY completado hace más de {@code orphanAge} que ningún ítem usa (nunca otro propósito).</li>
     * </ul>
     * Después, en una transacción con el bloqueo asesor de limpieza de la institución (una sola instancia), regla R-B: se bloquean
     * los cursos afectados, ordenados, ANTES de cargar sus ítems; luego cada fila de vídeo (orden curso → vídeo) solo si sigue
     * abandonada, y el DELETE es condicional: un vídeo cuya subida terminó entretanto se conserva con su ítem.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public CleanupResult cleanup(Instant now, Duration staleUploadAge, Duration orphanAge) {
        Set<UUID> abandoned = Set.of();
        if (videos.bunnyConfigured() || videos.videoServiceConfigured()) {
            List<UUID> stale = videos.staleUploads(now.minus(staleUploadAge));
            if (!stale.isEmpty()) abandoned = videos.confirmAbandoned(stale);          // GET al proveedor, sin conexión retenida
        }
        Set<UUID> confirmed = abandoned;
        return tx.execute(st -> {
            Boolean locked = jdbc.queryForObject(
                    "SELECT pg_try_advisory_xact_lock(hashtextextended('material-cleanup:' || coalesce(current_setting('app.tenant_id', true), ''), 0))",
                    Boolean.class);
            if (!Boolean.TRUE.equals(locked)) return new CleanupResult(0, 0, 0, 0);
            int staleVideos = confirmed.isEmpty() ? 0 : removeAbandonedVideos(confirmed);
            Instant orphanBefore = now.minus(orphanAge);
            int staleS3 = removeStaleS3Uploads(orphanBefore);           // antes que el barrido de PENDING (FK NO ACTION)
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
     * Subidas a S3 nunca completadas ({@code orphanAge}, 24 h): ítem, vídeo, asset PENDING y objeto (tras el commit). R-B: cursos
     * bloqueados (ordenados) antes de cargar ítems; se relee el estado bajo el bloqueo y lo completado entretanto se conserva.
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
                removeItem(i);                                         // vídeo y asset incluidos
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
            if (!videos.lockAbandoned(videoId)) continue;                                // la subida terminó entretanto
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
     * Firma nueva para reanudar una subida pendiente: Bunny (la anterior caduca a las 24 h) o URL de PUT nueva del servicio de vídeo (la
     * llamada va sin transacción; 410 VIDEO_UPLOAD_EXPIRED / 409 VIDEO_UPLOAD_NOT_PENDING). 404 si el ítem no es un vídeo de Bunny ni del
     * servicio de vídeo.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public VideoUploadTicket renewVideoUpload(UUID itemId) {
        VideoView v = editableVideoOf(itemId, Set.of(MediaProvider.BUNNY, MediaProvider.VIDEO_SERVICE, MediaProvider.S3));
        if (v.provider() == MediaProvider.VIDEO_SERVICE) {
            return VideoUploadTicket.videoService(itemId, v.externalId(), videos.renewVideoServiceUpload(v.id()));
        }
        return VideoUploadTicket.of(itemId, videos.signUpload(v.id()));   // S3: 404 (nunca se firma)
    }

    /** El catálogo avisa antes de borrar el curso: se borran los objetos de S3 y los vídeos (las filas caerían por cascada). */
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

    // ------------------------------------------------------------------ ayudantes (los usan también las tareas siguientes)

    /**
     * Bloquea el curso ANTES de cargar la sección: así la posición leída es la vigente tras esperar el bloqueo (si se cargara antes,
     * el contexto de persistencia conservaría una posición obsoleta y dos secciones podrían acabar con la misma).
     */
    CourseSection lockedEditableSection(UUID sectionId) {
        UUID courseId = sections.findCourseId(sectionId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        access.requireWrite(courseId);
        lockCourse(courseId);
        return section(sectionId);
    }

    /** Como {@link #lockedEditableSection} pero para ítems: el bloqueo del curso precede a la carga de la entidad (regla B3 / T8-I1). */
    CourseItem lockedEditableItem(UUID itemId) {
        UUID courseId = items.findCourseId(itemId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        access.requireWrite(courseId);
        lockCourse(courseId);
        return items.findById(itemId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    /** Comprueba (sin cargar la sección) que existe, que el usuario puede editar su curso y que el curso admite escrituras. */
    void requireEditableSectionCourse(UUID sectionId) {
        access.requireWrite(sections.findCourseId(sectionId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND)));
    }

    /** Aislamiento entre instituciones: {@code @TenantId} filtra por la institución actual, así que una sección ajena es 404. */
    CourseSection section(UUID sectionId) {
        return sections.findById(sectionId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    CourseSection editableSection(UUID sectionId) {
        CourseSection s = section(sectionId);
        access.requireWrite(s.getCourseId());
        return s;
    }

    /** Borra el ítem y, después, su archivo (objeto de S3 tras el commit) o su vídeo. */
    void removeItem(CourseItem i) {
        events.publishEvent(new ItemDeleting(i.getCourseId(), i.getId(), i.getKind()));   // antes de la cascada de la fila
        items.delete(i);
        items.flush();
        if (i.getAssetId() != null && !items.existsByAssetId(i.getAssetId())) assets.delete(i.getAssetId());
        if (i.getVideoId() != null) {
            UUID videoAsset = videos.find(i.getVideoId()).map(VideoView::assetId).orElse(null);
            videos.delete(i.getVideoId());                       // S3: la fila sale antes que su asset (FK NO ACTION)
            if (videoAsset != null) assets.delete(videoAsset);   // objeto de R2 tras el commit
        }
        events.publishEvent(new ItemDeleted(i.getCourseId(), i.getId(), i.getKind()));
    }

    /** Solo la fila del ítem (la limpieza borra después el vídeo con un DELETE condicional). */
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

    /** Recorta por puntos de código (MAX_TITLE caracteres reales), sin partir un par suplente. */
    static String truncate(String s) {
        return s.codePointCount(0, s.length()) > MAX_TITLE ? s.substring(0, s.offsetByCodePoints(0, MAX_TITLE)) : s;
    }

    /**
     * "Clase_1-final.mp4" → "Clase 1 final" (mismo criterio que el frontend, {@code titleFromFilename} de lib/material/files.ts):
     * sin extensión, guiones y guiones bajos como espacios; si no queda nada («.pdf») se usa el nombre original completo.
     */
    static String titleFromFilename(String filename) {
        String stem = filename.replaceAll("\\.[^.]+$", "").replaceAll("[_-]+", " ").replaceAll("\\s+", " ").strip();
        return truncate(stem.isEmpty() ? filename : stem);
    }

    static UUID userId() { return AuthenticatedPrincipal.current().userId(); }
}
