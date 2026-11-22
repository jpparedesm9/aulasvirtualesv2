package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.certificate.internal.IssuedStore.Filter;
import cloud.aulasvirtuales.lms.certificate.internal.IssuedStore.Found;
import cloud.aulasvirtuales.lms.certificate.internal.IssuedStore.Issued;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.storage.Assets;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: CertificateReadService
 *
 * Lecturas de lo emitido (spec frente C §6.5, §8): «Mis certificados» de la persona, la lista de la institución
 * ({@code certificate:manage}) y el acceso al PDF. El PDF lo ve quien lo recibió mientras esté vigente (revocado ⇒ 409), quien tiene
 * {@code certificate:issue} en el curso y, si está restringido a sus paralelos, solo para estudiantes que ve (Ruling 14), y quien tiene
 * {@code certificate:manage}; para cualquier otra persona el certificado no existe (404).
 */
@Service
public class CertificateReadService {

    /**
     * Un certificado de quien pregunta, de la foto: {@code hours} nula si la plantilla no la imprimió. {@code issuedOn}: el día impreso
     * en el PDF (zona de la plataforma, {@code app.certificate.zone}), el que debe verse en pantalla.
     */
    public record MyCertificateItem(UUID id, String code, CertificateType type, String status, String courseName, BigDecimal hours,
                                    Instant issuedAt, LocalDate issuedOn, String verificationUrl) { }

    /** Un renglón de la lista de la institución; {@code manual}: emitido a mano; {@code revokedAt}: nulo si está vigente.
     * {@code issuedOn} y {@code revokedOn}: esos instantes como día en la zona de la plataforma (el del PDF). */
    public record InstitutionItem(UUID id, String code, CertificateType type, String status, String participantName, String courseName,
                                  Instant issuedAt, LocalDate issuedOn, boolean manual, Instant revokedAt, LocalDate revokedOn) { }

    public record InstitutionPage(List<InstitutionItem> items, long total) { }

    static final int DEFAULT_SIZE = 50;
    static final int MAX_SIZE = 100;
    static final int MAX_QUERY = 100;
    private static final Set<String> STATUSES = Set.of("VALID", "REVOKED");

    private final IssuedStore store;
    private final Permissions permissions;
    private final Courses courses;
    private final CourseGroups groups;
    private final Assets assets;
    private final ZoneId zone;

    CertificateReadService(IssuedStore store, Permissions permissions, Courses courses, CourseGroups groups, Assets assets,
                           CertificateProperties props) {
        this.store = store;
        this.permissions = permissions;
        this.courses = courses;
        this.groups = groups;
        this.assets = assets;
        this.zone = props.zoneId();
    }

    /** Los certificados de quien pregunta, vigentes y revocados, el más reciente primero. */
    @Transactional(readOnly = true)
    public List<MyCertificateItem> mine() {
        return store.mine(currentUser()).stream().map(m -> new MyCertificateItem(m.id(), m.code(), m.type(), m.status(), m.courseName(),
                m.hours(), m.issuedAt(), day(m.issuedAt()), m.verificationUrl())).toList();
    }

    /**
     * Lista de la institución, la más reciente primero. Permiso (403), luego valores (422). {@code q} busca en el código (comparado ya
     * normalizado, con o sin guiones), el nombre de quien lo recibió y el curso, como impresos. {@code from}/{@code to}: días
     * {@code yyyy-MM-dd} inclusivos en la zona de la plataforma. {@code page} desde 0; {@code size} hasta {@value #MAX_SIZE}.
     */
    @Transactional(readOnly = true)
    public InstitutionPage list(String q, String status, String courseId, String from, String to, int page, int size) {
        if (!permissions.has(currentUser(), Capabilities.CERTIFICATE_MANAGE)) throw new DomainException(ErrorCode.FORBIDDEN);
        String text = q == null ? "" : q.trim();
        if (text.length() > MAX_QUERY) throw new DomainException(ErrorCode.VALIDATION);
        String normalized = CodeGenerator.normalize(text);
        String wantedStatus = status == null || status.isBlank() ? null : status;
        if (wantedStatus != null && !STATUSES.contains(wantedStatus)) throw new DomainException(ErrorCode.VALIDATION);
        Filter filter = new Filter(normalized.isEmpty() ? null : "%" + like(normalized) + "%", text.isEmpty() ? null : "%" + like(text) + "%",
                wantedStatus, uuid(courseId), startOf(day(from), 0), startOf(day(to), 1));
        int pageSize = size < 1 ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);
        int pageNumber = Math.max(0, page);
        Found found = store.search(filter, Math.multiplyExact(pageNumber, pageSize), pageSize);
        return new InstitutionPage(found.items().stream().map(l -> new InstitutionItem(l.id(), l.code(), l.type(), l.status(),
                l.participantName(), l.courseName(), l.issuedAt(), day(l.issuedAt()), l.manual(), l.revokedAt(), day(l.revokedAt()))).toList(), found.total());
    }

    /** URL firmada del PDF para verlo en el navegador; ver las reglas de acceso en la descripción de la clase. */
    @Transactional(readOnly = true)
    public String pdfUrl(UUID certificateId) {
        UUID me = currentUser();
        Issued c = store.find(certificateId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!staffMaySee(me, c)) {
            if (!me.equals(c.userId())) throw new DomainException(ErrorCode.NOT_FOUND);
            if (c.revoked()) throw new DomainException(ErrorCode.CERTIFICATE_REVOKED);
        }
        if (c.pdfAssetId() == null) throw new DomainException(ErrorCode.NOT_FOUND);
        return assets.downloadUrl(c.pdfAssetId(), true);
    }

    private boolean staffMaySee(UUID me, Issued c) {
        if (permissions.has(me, Capabilities.CERTIFICATE_MANAGE)) return true;
        if (c.courseId() == null || c.userId() == null) return false;
        CourseView course = courses.require(c.courseId());
        if (!permissions.has(me, Capabilities.CERTIFICATE_ISSUE, course.nodeId())) return false;
        return !groups.isRestricted(me, c.courseId()) || groups.visibleStudents(me, c.courseId(), List.of(c.userId())).contains(c.userId());
    }

    private LocalDate day(Instant at) { return at == null ? null : LocalDate.ofInstant(at, zone); }

    private static String like(String raw) { return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_"); }

    private static UUID uuid(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            throw new DomainException(ErrorCode.VALIDATION);
        }
    }

    private static LocalDate day(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw new DomainException(ErrorCode.VALIDATION);
        }
    }

    /** El inicio del día {@code date} más {@code plusDays} días en la zona de la plataforma; nulo si no hay fecha. */
    private Instant startOf(LocalDate date, int plusDays) {
        return date == null ? null : date.plusDays(plusDays).atStartOfDay(zone).toInstant();
    }

    private static UUID currentUser() { return AuthenticatedPrincipal.current().userId(); }
}
