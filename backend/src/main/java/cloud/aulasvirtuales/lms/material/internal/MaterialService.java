package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.material.ItemDeleted;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.ItemPublished;
import cloud.aulasvirtuales.lms.material.Materials;
import cloud.aulasvirtuales.lms.material.PublicationStatus;
import cloud.aulasvirtuales.lms.material.QuotaView;
import cloud.aulasvirtuales.lms.material.internal.MaterialViews.CourseMaterialView;
import cloud.aulasvirtuales.lms.material.internal.MaterialViews.ItemView;
import cloud.aulasvirtuales.lms.material.internal.MaterialViews.SectionView;
import cloud.aulasvirtuales.lms.material.internal.domain.CourseItem;
import cloud.aulasvirtuales.lms.material.internal.domain.CourseSection;
import cloud.aulasvirtuales.lms.material.internal.repo.CourseItemRepository;
import cloud.aulasvirtuales.lms.material.internal.repo.CourseSectionRepository;
import cloud.aulasvirtuales.lms.media.VideoView;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.media.YouTubeLink;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import java.net.URI;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Secciones e ítems del material de un curso. Toda operación que cambia posiciones toma antes un bloqueo asesor por curso:
 * así dos reordenaciones simultáneas se serializan y las posiciones quedan densas (0..n-1) sin chocar con el UNIQUE diferido.
 */
@Service
@Transactional
public class MaterialService implements Materials {

    static final int MAX_TITLE = 255;

    final CourseSectionRepository sections;
    final CourseItemRepository items;
    final MaterialAccess access;
    final MaterialViews views;
    final Assets assets;
    final Videos videos;
    final QuotaService quotas;
    final ApplicationEventPublisher events;
    final JdbcTemplate jdbc;
    final TransactionTemplate tx;

    public MaterialService(CourseSectionRepository sections, CourseItemRepository items, MaterialAccess access, MaterialViews views,
                           Assets assets, Videos videos, QuotaService quotas, ApplicationEventPublisher events,
                           JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        this.sections = sections;
        this.items = items;
        this.access = access;
        this.views = views;
        this.assets = assets;
        this.videos = videos;
        this.quotas = quotas;
        this.events = events;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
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

    // ------------------------------------------------------------------ lectura

    /** Editores: todo (salvo que pidan la vista de estudiante). Resto: solo secciones e ítems vivos. */
    @Transactional(readOnly = true)
    public CourseMaterialView material(UUID courseId, boolean studentView) {
        CourseView c = access.requireView(courseId);
        boolean editor = access.canEdit(c);
        return views.course(courseId, editor, sections.findByCourseIdOrderByPositionAsc(courseId),
                items.findByCourseIdOrderByPositionAsc(courseId), studentView || !editor, Instant.now());
    }

    // ------------------------------------------------------------------ secciones

    public SectionView createSection(UUID courseId, String title, String summary) {
        access.requireEdit(courseId);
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

    /** Enlace externo en borrador; el título por defecto es el host. */
    public ItemView createLink(UUID sectionId, String title, String url) {
        URI uri = LinkPolicy.require(url);
        CourseSection s = lockedEditableSection(sectionId);
        String name = blank(title) ? uri.getHost() : title.strip();
        CourseItem i = items.save(CourseItem.link(UUID.randomUUID(), s.getCourseId(), s.getId(), truncate(name),
                nextItemPosition(s.getId()), uri.toString(), userId()));
        return views.item(i, s, Instant.now());
    }

    /** Vídeo de YouTube en borrador. El título por defecto se pide por oEmbed fuera de toda transacción (≤ 3 s). */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ItemView createYouTube(UUID sectionId, String title, String url) {
        YouTubeLink link = videos.parseYouTube(url);
        tx.executeWithoutResult(st -> requireEditableSectionCourse(sectionId));          // permisos antes de salir a la red
        String name = blank(title) ? videos.youTubeTitle(link) : title.strip();
        UUID me = userId();
        return tx.execute(st -> {
            CourseSection s = lockedEditableSection(sectionId);
            VideoView v = videos.createYouTube(link, name, me);
            CourseItem i = items.save(CourseItem.video(UUID.randomUUID(), s.getCourseId(), s.getId(), truncate(name),
                    nextItemPosition(s.getId()), v.id(), me));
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

    /** Mueve el ítem a {@code position} de una sección del mismo curso (también la propia); renumera origen y destino. */
    public ItemView moveItem(UUID itemId, UUID targetSectionId, int position) {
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
        Instant now = Instant.now();
        switch (status) {
            case DRAFT -> i.unpublish();
            case PUBLISHED -> {
                if (i.getStatus() != PublicationStatus.PUBLISHED) {
                    i.publish(now);
                    events.publishEvent(new ItemPublished(i.getCourseId(), i.getSectionId(), i.getId()));
                }
            }
            case SCHEDULED -> i.schedule(future(publishAt, now));
        }
        return views.item(i, section(i.getSectionId()), now);
    }

    /**
     * Materializa lo programado cuya fecha llegó (la lectura ya lo trata como publicado) y deja {@code publish_at} como estaba.
     * Devuelve cuántas filas cambió. Cada ítem emite {@link ItemPublished} una sola vez: al pasar a PUBLISHED deja de ser candidato.
     * Regla del libro de decisiones: se bloquea cada curso afectado ANTES de cargar sus entidades, para no pisar a una edición concurrente.
     */
    public int publishDue(Instant now) {
        List<UUID> courseIds = jdbc.queryForList("""
                SELECT course_id FROM course_section WHERE status = 'SCHEDULED' AND publish_at <= ?
                UNION
                SELECT course_id FROM course_item WHERE status = 'SCHEDULED' AND publish_at <= ?
                ORDER BY 1""", UUID.class, Timestamp.from(now), Timestamp.from(now));
        courseIds.forEach(this::lockCourse);
        int changed = 0;
        for (CourseSection s : sections.findByStatusAndPublishAtLessThanEqual(PublicationStatus.SCHEDULED, now)) {
            s.publish(s.getPublishAt());
            changed++;
        }
        for (CourseItem i : items.findByStatusAndPublishAtLessThanEqual(PublicationStatus.SCHEDULED, now)) {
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
     * Comprueba permiso, tamaño máximo y cuota, y firma el PUT. Ningún byte pasa por aquí. Bloquea el curso como el resto de
     * mutaciones del material; la cuota se vuelve a comprobar al completar (bajo {@link QuotaService#lockInstitution()}).
     */
    public UploadTicket requestFileUpload(UUID courseId, String filename, String contentType, long sizeBytes) {
        access.requireEdit(courseId);
        lockCourse(courseId);
        quotas.checkFileUpload(sizeBytes);
        return assets.requestUpload(new UploadRequest(filename, contentType, sizeBytes, UploadRequest.Visibility.PRIVATE,
                AssetPurpose.COURSE_MATERIAL), userId());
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
        access.requireEdit(courseId);
        lockCourse(courseId);
        return section(sectionId);
    }

    /** Como {@link #lockedEditableSection} pero para ítems: el bloqueo del curso precede a la carga de la entidad (regla B3 / T8-I1). */
    CourseItem lockedEditableItem(UUID itemId) {
        UUID courseId = items.findCourseId(itemId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        access.requireEdit(courseId);
        lockCourse(courseId);
        return items.findById(itemId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    /** Comprueba (sin cargar la sección) que existe y que el usuario puede editar su curso. */
    void requireEditableSectionCourse(UUID sectionId) {
        access.requireEdit(sections.findCourseId(sectionId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND)));
    }

    /** Aislamiento entre instituciones: {@code @TenantId} filtra por la institución actual, así que una sección ajena es 404. */
    CourseSection section(UUID sectionId) {
        return sections.findById(sectionId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    CourseSection editableSection(UUID sectionId) {
        CourseSection s = section(sectionId);
        access.requireEdit(s.getCourseId());
        return s;
    }

    /** Borra el ítem y, después, su archivo (objeto de S3 tras el commit) o su vídeo. */
    void removeItem(CourseItem i) {
        items.delete(i);
        items.flush();
        if (i.getAssetId() != null) assets.delete(i.getAssetId());
        if (i.getVideoId() != null) videos.delete(i.getVideoId());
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

    static String truncate(String s) { return s.length() > MAX_TITLE ? s.substring(0, MAX_TITLE) : s; }

    static UUID userId() { return AuthenticatedPrincipal.current().userId(); }
}
