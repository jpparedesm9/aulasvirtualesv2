package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.certificate.internal.TemplateStore.SignatureRef;
import cloud.aulasvirtuales.lms.certificate.internal.TemplateStore.Template;
import cloud.aulasvirtuales.lms.certificate.internal.render.CertificateRenderer;
import cloud.aulasvirtuales.lms.certificate.internal.render.CertificateSnapshot;
import cloud.aulasvirtuales.lms.certificate.internal.render.CertificateStyle;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.theming.ThemeAssets;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: TemplateService
 *
 * Certificate templates of the institution (spec front C §5.2) with their permissions: managing them and the preview require
 * {@code certificate:manage} (institution); the list is also visible to whoever has {@code certificate:issue} or {@code course:update} on
 * the course they indicate, in order to pick a template. Logo and signatures: {@code PUBLIC} {@code BRANDING} {@code READY} assets of the
 * institution, PNG or JPEG (otherwise 422 {@code CERTIFICATE_TEMPLATE_IMAGE_INVALID}). {@link #forCourse} is the entry point the
 * issuance consumes.
 */
@Service
public class TemplateService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(TemplateService.class);

    public static final int MAX_SIGNATURES = CertificateSnapshot.MAX_SIGNATURES;

    /** Implicit default when the institution has not saved any template (spec §5.2). */
    public static final String IMPLICIT_ACCENT = "#0f3d63";

    private static final Set<String> IMAGE_TYPES = Set.of("image/png", "image/jpeg");
    private static final Pattern COLOR = Pattern.compile("^#[0-9a-fA-F]{6}$");

    /** What the saver submits; absent {@code show*} flags default to yes for hours, dates and grade, and no for period and national ID. */
    public record TemplateInput(String name, String style, String accentColor, UUID logoAssetId, List<SignatureInput> signatures,
                                Boolean showHours, Boolean showDates, Boolean showGrade, Boolean showPeriod, Boolean showNationalId,
                                String footerText, Boolean isDefault) { }

    public record SignatureInput(UUID assetId, String name, String role) { }

    public record SignatureView(UUID assetId, String url, String name, String role) { }

    /** {@code usedBy}: courses that use it (those that chose it and, if it is the default, the active ones with no choice). */
    public record TemplateView(UUID id, String name, CertificateStyle style, String accentColor, UUID logoAssetId, String logoUrl,
                               List<SignatureView> signatures, boolean showHours, boolean showDates, boolean showGrade, boolean showPeriod,
                               boolean showNationalId, String footerText, boolean isDefault, int usedBy) { }

    /**
     * What the issuance needs to build a {@link CertificateSnapshot}: design, accent, which data is printed, footer and the images
     * already read (PNG/JPEG; null {@code logo} = the institution's name is printed) with the asset id of each one (null if it could
     * not be read), so the stored snapshot names them without copying their bytes.
     */
    public record ResolvedTemplate(CertificateStyle style, String accentColor, boolean showHours, boolean showDates, boolean showGrade,
                                   boolean showPeriod, boolean showNationalId, String footerText, byte[] logo, UUID logoAssetId,
                                   List<ResolvedSignature> signatures) { }

    public record ResolvedSignature(byte[] image, UUID assetId, String name, String role) { }

    private final TemplateStore store;
    private final Permissions permissions;
    private final Assets assets;
    private final ThemeAssets theme;
    private final Courses courses;
    private final CertificateRenderer renderer = new CertificateRenderer();
    private final CertificateClock clock;
    private final TenantLookup tenants;
    private final CertificateProperties props;

    TemplateService(TemplateStore store, Permissions permissions, Assets assets, ThemeAssets theme, Courses courses, CertificateClock clock,
                    TenantLookup tenants, CertificateProperties props) {
        this.store = store;
        this.permissions = permissions;
        this.assets = assets;
        this.theme = theme;
        this.courses = courses;
        this.clock = clock;
        this.tenants = tenants;
        this.props = props;
    }

    /**
     * {@code courseId}: course the template is being chosen for; having {@code certificate:issue} or {@code course:update} (whoever
     * configures the course, Ruling 15) on it is enough to read the list.
     */
    @Transactional(readOnly = true)
    public List<TemplateView> list(UUID courseId) {
        UUID me = currentUser();
        if (!permissions.has(me, Capabilities.CERTIFICATE_MANAGE)) {
            if (courseId == null) throw new DomainException(ErrorCode.FORBIDDEN);
            CourseView course = courses.require(courseId);
            if (!permissions.has(me, Capabilities.CERTIFICATE_ISSUE, course.nodeId())
                    && !permissions.has(me, Capabilities.COURSE_UPDATE, course.nodeId())) {
                throw new DomainException(ErrorCode.FORBIDDEN);
            }
        }
        Map<UUID, Integer> explicit = store.explicitUsage();
        int unchosen = store.enabledWithoutChoice();
        return store.list().stream().map(t -> view(t, explicit.getOrDefault(t.id(), 0) + (t.isDefault() ? unchosen : 0))).toList();
    }

    @Transactional
    public TemplateView create(TemplateInput in) {
        requireManage();
        Template t = validated(UUID.randomUUID(), in);
        if (store.nameTaken(t.name(), null)) throw new DomainException(ErrorCode.CERTIFICATE_TEMPLATE_NAME_TAKEN);
        try {
            store.insert(t);
        } catch (DuplicateKeyException e) {
            throw new DomainException(ErrorCode.CERTIFICATE_TEMPLATE_NAME_TAKEN);
        }
        return view(t, 0);
    }

    @Transactional
    public TemplateView update(UUID id, TemplateInput in) {
        requireManage();
        if (store.find(id).isEmpty()) throw new DomainException(ErrorCode.NOT_FOUND);
        Template t = validated(id, in);
        if (store.nameTaken(t.name(), id)) throw new DomainException(ErrorCode.CERTIFICATE_TEMPLATE_NAME_TAKEN);
        try {
            store.update(t);
        } catch (DuplicateKeyException e) {
            throw new DomainException(ErrorCode.CERTIFICATE_TEMPLATE_NAME_TAKEN);
        }
        return view(t, usage(t));
    }

    /** 409 if any course uses it; the default one also counts the active courses that did not choose (another must be marked first). */
    @Transactional
    public void delete(UUID id) {
        requireManage();
        Template t = store.find(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (usage(t) > 0) throw new DomainException(ErrorCode.CERTIFICATE_TEMPLATE_IN_USE);
        store.delete(id);
    }

    /** Sample PDF with the received template (without saving it): an invented participant, 40 h, grade 82 %, code {@code XXXX-XXXX-XXXX}. */
    @Transactional(readOnly = true)
    public byte[] preview(TemplateInput in, String type) {
        requireManage();
        if (!"PARTICIPATION".equals(type) && !"APPROVAL".equals(type)) throw new DomainException(ErrorCode.VALIDATION);
        Template t = validated(UUID.randomUUID(), in);
        ResolvedTemplate r = resolve(t);
        TenantInfo tenant = tenants.require();
        LocalDate today = LocalDate.ofInstant(clock.now(), props.zoneId());
        String host = tenant.primaryHostname() == null ? "example.org" : tenant.primaryHostname();
        List<CertificateSnapshot.Signature> signatures = r.signatures().stream()
                .map(s -> new CertificateSnapshot.Signature(s.image(), s.name(), s.role())).toList();
        return renderer.render(new CertificateSnapshot(tenant.defaultLocale() == null ? "es" : tenant.defaultLocale(), type, tenant.name(),
                "María Fernanda López Andrade", r.showNationalId() ? "1712345678" : null, "Seguridad y salud ocupacional",
                r.showHours() ? new BigDecimal("40") : null, r.showDates() ? today.minusDays(30) : null, r.showDates() ? today : null,
                r.showGrade() && "APPROVAL".equals(type) ? 82 : null, r.showPeriod() ? "Periodo de ejemplo" : null, today,
                "XXXX-XXXX-XXXX", "https://" + host + "/verificar/XXXX-XXXX-XXXX", r.style(), r.accentColor(), r.logo(), signatures,
                r.footerText()));
    }

    /**
     * Function: forCourse
     *
     * The template used to issue in the course: the one the course chose, otherwise the saved default, otherwise the implicit one.
     * No permissions (the issuance uses it and has already checked them). Reads the images with {@link Assets#open} (another
     * connection): call it before opening the transaction of the row being inserted.
     */
    public ResolvedTemplate forCourse(UUID courseId) {
        Optional<Template> chosen = store.courseTemplateId(courseId).flatMap(store::find);
        Template t = chosen.or(store::findDefault).orElse(null);
        return t == null ? resolve(implicit()) : resolve(t);
    }

    private static Template implicit() {
        return new Template(null, "", CertificateStyle.CLASSIC, IMPLICIT_ACCENT, null, List.of(), true, true, true, false, false, null, true);
    }

    private ResolvedTemplate resolve(Template t) {
        UUID logoId = t.logoAssetId() != null ? t.logoAssetId() : themeLogoId();
        byte[] logo = logoId == null ? null : read(logoId);
        List<ResolvedSignature> signatures = new ArrayList<>();
        for (SignatureRef s : t.signatures()) {
            byte[] image = s.assetId() == null ? null : read(s.assetId());
            signatures.add(new ResolvedSignature(image, image == null ? null : s.assetId(), s.name(), s.role()));
        }
        return new ResolvedTemplate(t.style(), t.accentColor(), t.showHours(), t.showDates(), t.showGrade(), t.showPeriod(),
                t.showNationalId(), t.footerText(), logo, logo == null ? null : logoId, signatures);
    }

    /** The theme's logo, only if it is PNG or JPEG; otherwise null (the PDF prints the institution's name). */
    private UUID themeLogoId() {
        return theme.logoAssetId().filter(id -> assets.find(id).map(a -> IMAGE_TYPES.contains(a.contentType())).orElse(false))
                .orElse(null);
    }

    /**
     * Bytes of the asset, or null if they cannot be read (deleted row, object missing from the store, S3 down or not configured): the
     * PDF is produced without that image instead of blocking the issuance over a broken logo.
     */
    private byte[] read(UUID assetId) {
        try (InputStream in = assets.open(assetId)) {
            return in.readAllBytes();
        } catch (RuntimeException | IOException e) {
            log.warn("Imagen de plantilla ilegible, el certificado sale sin ella (asset {}): {}", assetId, e.toString());
            return null;
        }
    }

    private int usage(Template t) {
        return store.explicitUsage().getOrDefault(t.id(), 0) + (t.isDefault() ? store.enabledWithoutChoice() : 0);
    }

    private TemplateView view(Template t, int usedBy) {
        List<SignatureView> signatures = t.signatures().stream()
                .map(s -> new SignatureView(s.assetId(), url(s.assetId()), s.name(), s.role())).toList();
        return new TemplateView(t.id(), t.name(), t.style(), t.accentColor(), t.logoAssetId(), url(t.logoAssetId()), signatures, t.showHours(),
                t.showDates(), t.showGrade(), t.showPeriod(), t.showNationalId(), t.footerText(), t.isDefault(), usedBy);
    }

    private String url(UUID assetId) { return assetId == null ? null : assets.publicUrl(assetId).orElse(null); }

    /** Values (422 {@code VALIDATION}) and images (422 {@code CERTIFICATE_TEMPLATE_IMAGE_INVALID}) of what the saver submits. */
    private Template validated(UUID id, TemplateInput in) {
        if (in == null || in.name() == null || in.style() == null || in.accentColor() == null) throw new DomainException(ErrorCode.VALIDATION);
        String name = in.name().trim();
        if (name.isEmpty() || name.length() > 80) throw new DomainException(ErrorCode.VALIDATION);
        CertificateStyle style;
        try {
            style = CertificateStyle.valueOf(in.style());
        } catch (IllegalArgumentException e) {
            throw new DomainException(ErrorCode.VALIDATION);
        }
        if (!COLOR.matcher(in.accentColor()).matches()) throw new DomainException(ErrorCode.VALIDATION);
        String footer = in.footerText() == null || in.footerText().isBlank() ? null : in.footerText().trim();
        if (footer != null && footer.length() > 120) throw new DomainException(ErrorCode.VALIDATION);
        List<SignatureInput> signatures = in.signatures() == null ? List.of() : in.signatures();
        if (signatures.size() > MAX_SIGNATURES) throw new DomainException(ErrorCode.VALIDATION);
        List<SignatureRef> refs = new ArrayList<>();
        for (SignatureInput s : signatures) {
            if (s == null || s.name() == null || s.name().isBlank() || s.name().trim().length() > 80) throw new DomainException(ErrorCode.VALIDATION);
            String role = s.role() == null ? "" : s.role().trim();
            if (role.length() > 80) throw new DomainException(ErrorCode.VALIDATION);
            refs.add(new SignatureRef(s.assetId(), s.name().trim(), role));
        }
        requireImages(in.logoAssetId(), refs);
        return new Template(id, name, style, in.accentColor().toLowerCase(), in.logoAssetId(), refs, flag(in.showHours(), true),
                flag(in.showDates(), true), flag(in.showGrade(), true), flag(in.showPeriod(), false), flag(in.showNationalId(), false), footer,
                flag(in.isDefault(), false));
    }

    private void requireImages(UUID logo, List<SignatureRef> signatures) {
        Set<UUID> ids = new HashSet<>();
        if (logo != null) ids.add(logo);
        signatures.stream().map(SignatureRef::assetId).filter(java.util.Objects::nonNull).forEach(ids::add);
        if (ids.isEmpty()) return;
        Map<UUID, AssetView> found = assets.findAll(ids);
        for (UUID id : ids) {
            AssetView a = found.get(id);
            boolean ok = a != null && "PUBLIC".equals(a.visibility()) && "BRANDING".equals(a.purpose()) && "READY".equals(a.status())
                    && IMAGE_TYPES.contains(a.contentType());
            if (!ok) throw new DomainException(ErrorCode.CERTIFICATE_TEMPLATE_IMAGE_INVALID);
        }
    }

    private static boolean flag(Boolean value, boolean fallback) { return value == null ? fallback : value; }

    private void requireManage() {
        if (!permissions.has(currentUser(), Capabilities.CERTIFICATE_MANAGE)) throw new DomainException(ErrorCode.FORBIDDEN);
    }

    private static UUID currentUser() { return AuthenticatedPrincipal.current().userId(); }
}
