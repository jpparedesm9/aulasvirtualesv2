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
 * Reads of what was issued (spec front C §6.5, §8): the person's «Mis certificados», the institution's list
 * ({@code certificate:manage}) and access to the PDF. The PDF is seen by whoever received it while it is valid (revoked ⇒ 409), by
 * whoever has {@code certificate:issue} on the course and, if restricted to their groups, only for students they can see (Ruling 14),
 * and by whoever has {@code certificate:manage}; for anyone else the certificate does not exist (404).
 */
@Service
public class CertificateReadService {

    /**
     * A certificate of the asker, from the snapshot: {@code hours} is null if the template did not print it. {@code issuedOn}: the day
     * printed on the PDF (platform zone, {@code app.certificate.zone}), the one that must be shown on screen.
     */
    public record MyCertificateItem(UUID id, String code, CertificateType type, String status, String courseName, BigDecimal hours,
                                    Instant issuedAt, LocalDate issuedOn, String verificationUrl) { }

    /** A row of the institution's list; {@code manual}: issued by hand; {@code revokedAt}: null if it is valid.
     * {@code issuedOn} and {@code revokedOn}: those instants as a day in the platform zone (the one on the PDF). */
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

    /** The asker's certificates, valid and revoked, most recent first. */
    @Transactional(readOnly = true)
    public List<MyCertificateItem> mine() {
        return store.mine(currentUser()).stream().map(m -> new MyCertificateItem(m.id(), m.code(), m.type(), m.status(), m.courseName(),
                m.hours(), m.issuedAt(), day(m.issuedAt()), m.verificationUrl())).toList();
    }

    /**
     * The institution's list, most recent first. Permission (403), then values (422). {@code q} searches the code (compared already
     * normalized, with or without hyphens), the name of whoever received it and the course, as printed. {@code from}/{@code to}: days
     * {@code yyyy-MM-dd}, inclusive, in the platform zone. {@code page} starts at 0; {@code size} up to {@value #MAX_SIZE}.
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

    /** Signed URL of the PDF to view it in the browser; see the access rules in the class description. */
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

    /** The start of the day {@code date} plus {@code plusDays} days in the platform zone; null if there is no date. */
    private Instant startOf(LocalDate date, int plusDays) {
        return date == null ? null : date.plusDays(plusDays).atStartOfDay(zone).toInstant();
    }

    private static UUID currentUser() { return AuthenticatedPrincipal.current().userId(); }
}
