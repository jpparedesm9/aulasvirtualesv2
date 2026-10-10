package cloud.aulasvirtuales.lms.site.internal;

import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.site.SiteHome;
import cloud.aulasvirtuales.lms.site.internal.content.SiteContentValidator;
import cloud.aulasvirtuales.lms.site.internal.domain.SiteHomeEntity;
import cloud.aulasvirtuales.lms.site.internal.domain.SiteHomeRevision;
import cloud.aulasvirtuales.lms.site.internal.repo.SiteHomeRepository;
import cloud.aulasvirtuales.lms.site.internal.repo.SiteHomeRevisionRepository;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Borrador, publicación e historial de la portada (spec §3 y §5). Toda mutación bloquea la fila {@code site_home} de la institución
 * (PESSIMISTIC_WRITE); no hay llamadas de red dentro de las transacciones.
 */
@Service
public class HomeService implements SiteHome {

    public static final int MAX_REVISIONS = 20;
    static final String EMPTY_DOC = "{\"schemaVersion\":1,\"blocks\":[]}";

    public record Home(JsonNode draft, int draftVersion, int publishedVersion, Instant publishedAt, boolean dirty, boolean showToSignedIn,
                       Map<String, String> assets) { }

    public record RevisionInfo(UUID id, int version, String note, Instant createdAt, UUID createdBy) { }

    private final SiteHomeRepository homes;
    private final SiteHomeRevisionRepository revisions;
    private final TenantLookup tenants;
    private final Courses courses;
    private final Assets assets;
    private final ObjectMapper mapper;
    private final PlatformSettings settings;

    public HomeService(SiteHomeRepository homes, SiteHomeRevisionRepository revisions, TenantLookup tenants, Courses courses,
                       Assets assets, ObjectMapper mapper, PlatformSettings settings) {
        this.homes = homes;
        this.revisions = revisions;
        this.tenants = tenants;
        this.courses = courses;
        this.assets = assets;
        this.mapper = mapper;
        this.settings = settings;
    }

    // ------------------------------------------------------------------ administración

    /** Lectura simple (sin bloqueo de escritura); solo si la fila no existe se crea (insert idempotente) y se vuelve a leer. */
    @Transactional
    public Home current() {
        UUID tenantId = TenantContext.require();
        SiteHomeEntity h = homes.findById(tenantId).orElse(null);
        if (h == null) {
            homes.insertIfAbsent(tenantId, EMPTY_DOC);
            h = homes.findById(tenantId).orElseThrow(() -> new DomainException(ErrorCode.INTERNAL_ERROR));
        }
        return view(h);
    }

    @Transactional
    public int saveDraft(int expectedVersion, JsonNode content, UUID actor) {
        SiteContentValidator.ValidatedContent v = validate(content);
        SiteHomeEntity h = row();
        if (h.getDraftVersion() != expectedVersion) throw new DomainException(ErrorCode.VERSION_CONFLICT);
        requireCoursesExist(v.courseIds());
        requireSiteImages(v.assetIds());
        h.saveDraft(mapper.writeValueAsString(v.doc()), actor);
        return h.getDraftVersion();
    }

    /** Resultado de publicar: {@code changed=false} si el borrador ya era lo publicado (no hay revisión ni auditoría). */
    public record Publication(Home home, boolean changed) { }

    /**
     * Publica el borrador. {@code expectedVersion} es opcional: si viene y no coincide con la versión actual del borrador, 409
     * {@code VERSION_CONFLICT} (otra sesión lo guardó después). La auditoría se escribe en esta misma transacción.
     */
    @Transactional
    public Publication publish(String note, UUID actor, Long expectedVersion) {
        SiteHomeEntity h = row();
        checkExpected(h, expectedVersion);
        if (h.getPublished() != null && mapper.readTree(h.getDraft()).equals(mapper.readTree(h.getPublished()))) {
            return new Publication(view(h), false);      // sin cambios: no duplica revisiones (p. ej. doble clic o tras descartar)
        }
        SiteContentValidator.ValidatedContent v = validate(mapper.readTree(h.getDraft()));
        requireCoursesExist(v.courseIds());
        requireSiteImages(v.assetIds());
        String content = mapper.writeValueAsString(v.doc());
        h.publish(content, h.isShowToSignedIn(), actor);
        SiteHomeRevision created = revisions.save(new SiteHomeRevision(h.getPublishedVersion(), content, blankToNull(note), actor));
        revisions.flush();
        prune(created.getId());
        audit(actor, "site.home.publish", "version=" + h.getPublishedVersion());
        return new Publication(view(h), true);
    }

    /** Conserva las {@link #MAX_REVISIONS} más recientes por fecha; la recién creada nunca se poda. */
    private void prune(UUID keep) {
        List<UUID> ids = revisions.idsNewestFirst();
        if (ids.size() <= MAX_REVISIONS) return;
        List<UUID> kept = new ArrayList<>(MAX_REVISIONS);
        kept.add(keep);
        for (UUID id : ids) {
            if (kept.size() >= MAX_REVISIONS) break;
            if (!id.equals(keep)) kept.add(id);
        }
        List<UUID> doomed = ids.stream().filter(id -> !kept.contains(id)).toList();
        revisions.deleteAllByIdInBatch(doomed);
    }

    @Transactional(readOnly = true)
    public List<RevisionInfo> revisions() {
        return revisions.summariesNewestFirst().stream()
                .map(r -> new RevisionInfo(r.getId(), r.getVersion(), r.getNote(), r.getCreatedAt(), r.getCreatedBy())).toList();
    }

    @Transactional(readOnly = true)
    public JsonNode revisionContent(UUID id) {
        return mapper.readTree(revision(id).getContent());
    }

    /** Copia la revisión al borrador (no publica). */
    @Transactional
    public Home restore(UUID revisionId, UUID actor, Long expectedVersion) {
        SiteHomeEntity h = row();
        checkExpected(h, expectedVersion);
        h.saveDraft(revision(revisionId).getContent(), actor);
        audit(actor, "site.home.restore", "revision=" + revisionId + " draftVersion=" + h.getDraftVersion());
        return view(h);
    }

    @Transactional
    public Home discard(UUID actor, Long expectedVersion) {
        SiteHomeEntity h = row();
        checkExpected(h, expectedVersion);
        h.saveDraft(h.getPublished() != null ? h.getPublished() : EMPTY_DOC, actor);
        audit(actor, "site.home.discard", "draftVersion=" + h.getDraftVersion());
        return view(h);
    }

    /** {@code null} = sin comprobación (compatibilidad); si viene, debe ser la versión actual del borrador. */
    private static void checkExpected(SiteHomeEntity h, Long expectedVersion) {
        if (expectedVersion != null && expectedVersion != h.getDraftVersion()) throw new DomainException(ErrorCode.VERSION_CONFLICT);
    }

    /** Auditoría en la transacción del servicio: si el insert falla, la mutación se revierte. */
    private void audit(UUID actor, String action, String detail) {
        settings.recordAudit(actor, action, null, "tenant=" + TenantContext.require() + " " + detail);
    }

    @Transactional
    public Home updateSettings(boolean showToSignedIn, UUID actor) {
        SiteHomeEntity h = row();
        h.setShowToSignedIn(showToSignedIn, actor);
        return view(h);
    }

    // ------------------------------------------------------------------ imágenes

    /** Ticket de subida de una imagen de la portada: SITE_IMAGE pública (la política de tipo y tamaño vive en {@code Assets}). */
    public UploadTicket requestImageUpload(String filename, String contentType, long sizeBytes, UUID owner) {
        return assets.requestUpload(new UploadRequest(filename, contentType, sizeBytes, UploadRequest.Visibility.PUBLIC, AssetPurpose.SITE_IMAGE), owner);
    }

    /** Completa la subida; solo assets SITE_IMAGE de la institución actual (el resto, o un id ajeno, da 422 sin distinguirlos). */
    public AssetView completeImage(UUID assetId) {
        AssetView a = assets.find(assetId).orElseThrow(() -> new DomainException(ErrorCode.ASSET_INVALID, "assetId"));
        if (!AssetPurpose.SITE_IMAGE.name().equals(a.purpose())) throw new DomainException(ErrorCode.ASSET_INVALID, "purpose");
        return assets.complete(assetId);
    }

    // ------------------------------------------------------------------ pública

    @Override
    @Transactional(readOnly = true)
    public PublicHome publicHome() {
        SiteHomeEntity h = homes.findById(TenantContext.require()).orElse(null);
        if (h == null || h.getPublished() == null) return new PublicHome(null, 0, h != null && h.isShowToSignedIn(), Map.of(), List.of());
        JsonNode content = mapper.readTree(h.getPublished());
        Set<UUID> assetIds = new LinkedHashSet<>();
        List<UUID> courseIds = new ArrayList<>();
        collect(content, assetIds, courseIds);
        return new PublicHome(content, h.getPublishedVersion(), h.isShowToSignedIn(), resolveAssets(assetIds), resolveCourses(courseIds));
    }

    /** Id → URL pública de los SITE_IMAGE públicos y READY de la institución; el resto (ajenos, borrados, pendientes) se omite. */
    private Map<String, String> resolveAssets(Set<UUID> ids) {
        Map<String, String> out = new LinkedHashMap<>();
        if (ids.isEmpty()) return out;
        for (Map.Entry<UUID, AssetView> e : assets.findAll(ids).entrySet()) {
            AssetView a = e.getValue();
            if (!"READY".equals(a.status()) || !"PUBLIC".equals(a.visibility()) || !AssetPurpose.SITE_IMAGE.name().equals(a.purpose())) continue;
            if (a.url() != null) out.put(e.getKey().toString(), a.url());
        }
        return out;
    }

    private List<FeaturedCourse> resolveCourses(List<UUID> ids) {
        if (ids.isEmpty()) return List.of();
        Map<UUID, CourseView> byId = new LinkedHashMap<>();
        for (CourseView c : courses.findAll(ids)) byId.put(c.id(), c);
        List<FeaturedCourse> out = new ArrayList<>();
        Set<UUID> seen = new HashSet<>();
        for (UUID id : ids) {
            CourseView c = byId.get(id);
            if (c != null && c.visible() && seen.add(id)) out.add(new FeaturedCourse(c.id(), c.fullName(), c.summary()));
        }
        return out;
    }

    /** Recorrido tolerante (no valida): el contenido publicado ya se validó al publicar y no debe romper la pública si cambian los idiomas. */
    private static void collect(JsonNode node, Set<UUID> assetIds, List<UUID> courseIds) {
        if (node == null) return;
        if (node.isObject()) {
            node.properties().forEach(e -> {
                JsonNode v = e.getValue();
                if (e.getKey().equals("assetId") && v.isString()) parseUuid(v.stringValue()).ifPresent(assetIds::add);
                else if (e.getKey().equals("courseIds") && v.isArray()) {
                    v.forEach(x -> { if (x.isString()) parseUuid(x.stringValue()).ifPresent(courseIds::add); });
                } else collect(v, assetIds, courseIds);
            });
        } else if (node.isArray()) {
            node.forEach(x -> collect(x, assetIds, courseIds));
        }
    }

    private static java.util.Optional<UUID> parseUuid(String s) {
        try {
            return java.util.Optional.of(UUID.fromString(s));
        } catch (IllegalArgumentException e) {
            return java.util.Optional.empty();
        }
    }

    // ------------------------------------------------------------------ interno

    /** Fila de la institución bloqueada para escritura; se crea con el borrador vacío si aún no existe. */
    private SiteHomeEntity row() {
        UUID tenantId = TenantContext.require();
        homes.insertIfAbsent(tenantId, EMPTY_DOC);
        return homes.lockById(tenantId).orElseThrow(() -> new DomainException(ErrorCode.INTERNAL_ERROR));
    }

    private SiteHomeRevision revision(UUID id) {
        return revisions.findById(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    private Home view(SiteHomeEntity h) {
        JsonNode draft = mapper.readTree(h.getDraft());
        JsonNode published = mapper.readTree(h.getPublished() != null ? h.getPublished() : EMPTY_DOC);
        Set<UUID> assetIds = new LinkedHashSet<>();
        collect(draft, assetIds, new ArrayList<>());
        collect(published, assetIds, new ArrayList<>());
        return new Home(draft, h.getDraftVersion(), h.getPublishedVersion(), h.getPublishedAt(), !draft.equals(published), h.isShowToSignedIn(),
                resolveAssets(assetIds));
    }

    private SiteContentValidator.ValidatedContent validate(JsonNode content) {
        TenantInfo t = tenants.require();
        Set<String> locales = new HashSet<>(t.supportedLocales());
        locales.add(t.defaultLocale());
        return new SiteContentValidator(locales, t.defaultLocale()).validate(content);
    }

    private void requireCoursesExist(Set<UUID> ids) {
        if (ids.isEmpty()) return;
        Set<UUID> found = new HashSet<>();
        courses.findAll(ids).forEach(c -> found.add(c.id()));
        for (UUID id : ids) {
            if (!found.contains(id)) throw new DomainException(ErrorCode.VALIDATION, "courseIds: unknown course " + id);
        }
    }

    /** Cada imagen referenciada debe ser un SITE_IMAGE público y READY de la institución actual (los ajenos no se ven por RLS). */
    private void requireSiteImages(Set<UUID> ids) {
        if (ids.isEmpty()) return;
        Map<UUID, AssetView> found = assets.findAll(ids);
        for (UUID id : ids) {
            AssetView a = found.get(id);
            if (a == null || !AssetPurpose.SITE_IMAGE.name().equals(a.purpose()) || !"READY".equals(a.status())
                    || !"PUBLIC".equals(a.visibility())) {
                throw new DomainException(ErrorCode.ASSET_INVALID, "assetId: " + id);
            }
        }
    }

    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.strip(); }
}
