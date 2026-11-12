package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.assignment.CourseGrades;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.catalog.PeriodRef;
import cloud.aulasvirtuales.lms.catalog.Periods;
import cloud.aulasvirtuales.lms.certificate.internal.TemplateService.ResolvedTemplate;
import cloud.aulasvirtuales.lms.certificate.internal.render.CertificateSnapshot;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Arma lo que se imprime en un certificado (spec frente C §5.3, §6.2) con los datos actuales: nombre visible y cédula de la persona,
 * nombre, horas, fechas y periodo del curso, nota (solo aprobación), nombre e idioma de la institución, y la plantilla ya resuelta. Los
 * datos que la plantilla apaga quedan nulos. Devuelve a la vez la entrada del renderizador (con las imágenes) y la foto que se guarda en
 * {@code certificate.snapshot} (con los ids de las imágenes, sin sus bytes). Las fechas se pasan a día en la zona horaria de la persona
 * (UTC si no tiene una válida).
 */
@Component
class SnapshotBuilder {

    /** Lo actual de la persona, el curso y la institución, antes de aplicar la plantilla. {@code gradePercent}: nula si no hay nota. */
    record Facts(String locale, String institutionName, String host, String participantName, String nationalId, ZoneId zone,
                 String courseName, BigDecimal hours, Instant startAt, Instant endAt, String periodName, Integer gradePercent) { }

    /** La foto guardada: lo impreso, con ids de asset en lugar de imágenes. */
    record Printed(String locale, CertificateType type, String institutionName, String participantName, String nationalId,
                   String courseName, BigDecimal hours, LocalDate startDate, LocalDate endDate, Integer gradePercent, String periodName,
                   LocalDate issuedOn, String code, String verificationUrl, String style, String accentColor, UUID logoAssetId,
                   List<PrintedSignature> signatures, String footer) { }

    record PrintedSignature(UUID assetId, String name, String role) { }

    /** Lo que recibe el renderizador y la foto en JSON. */
    record Built(CertificateSnapshot render, String snapshotJson) { }

    private final Courses courses;
    private final Periods periods;
    private final UserAccounts accounts;
    private final TenantLookup tenants;
    private final CertificateConfigStore configs;
    private final CertificateEvaluator evaluator;
    private final CertificateClock clock;
    private final ObjectMapper json;

    SnapshotBuilder(Courses courses, Periods periods, UserAccounts accounts, TenantLookup tenants, CertificateConfigStore configs,
                    CertificateEvaluator evaluator, CertificateClock clock, ObjectMapper json) {
        this.courses = courses;
        this.periods = periods;
        this.accounts = accounts;
        this.tenants = tenants;
        this.configs = configs;
        this.evaluator = evaluator;
        this.clock = clock;
        this.json = json;
    }

    /** 404 si el curso no existe o la persona no es una cuenta de la institución actual. */
    @Transactional(readOnly = true)
    Facts facts(UUID courseId, UUID userId, CertificateType type) {
        CourseView course = courses.require(courseId);
        UUID tenantId = TenantContext.require();
        UserAccount person = accounts.findById(userId).filter(u -> tenantId.equals(u.tenantId()))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        TenantInfo tenant = tenants.require();
        String period = course.periodId() == null ? null : periods.find(course.periodId()).map(PeriodRef::name).orElse(null);
        return new Facts(tenant.defaultLocale() == null ? "es" : tenant.defaultLocale(), tenant.name(), tenant.primaryHostname(),
                name(person), blankToNull(person.nationalId()), zone(person.timezone()), course.fullName(), course.hours(),
                course.startAt(), course.endAt(), period, type == CertificateType.APPROVAL ? gradePercent(courseId, userId) : null);
    }

    /** Aplica la plantilla a los datos: lo que ella apaga no se imprime ni se guarda. */
    Built build(Facts f, ResolvedTemplate tpl, CertificateType type, String code, Instant issuedAt) {
        String url = "https://" + f.host() + "/verificar/" + code;
        String nationalId = tpl.showNationalId() ? f.nationalId() : null;
        BigDecimal hours = tpl.showHours() ? f.hours() : null;
        LocalDate start = tpl.showDates() ? day(f.startAt(), f.zone()) : null;
        LocalDate end = tpl.showDates() ? day(f.endAt(), f.zone()) : null;
        Integer grade = tpl.showGrade() && type == CertificateType.APPROVAL ? f.gradePercent() : null;
        String period = tpl.showPeriod() ? f.periodName() : null;
        LocalDate issuedOn = day(issuedAt, f.zone());

        CertificateSnapshot render = new CertificateSnapshot(f.locale(), type.name(), f.institutionName(), f.participantName(), nationalId,
                f.courseName(), hours, start, end, grade, period, issuedOn, code, url, tpl.style(), tpl.accentColor(), tpl.logo(),
                tpl.signatures().stream().map(s -> new CertificateSnapshot.Signature(s.image(), s.name(), s.role())).toList(),
                tpl.footerText());
        Printed printed = new Printed(f.locale(), type, f.institutionName(), f.participantName(), nationalId, f.courseName(), hours, start,
                end, grade, period, issuedOn, code, url, tpl.style().name(), tpl.accentColor(), tpl.logoAssetId(),
                tpl.signatures().stream().map(s -> new PrintedSignature(s.assetId(), s.name(), s.role())).toList(), tpl.footerText());
        return new Built(render, json.writeValueAsString(printed));
    }

    /** La nota con la que se imprime la aprobación: solo si todas las tareas obligatorias están resueltas (si no, no se imprime). */
    private Integer gradePercent(UUID courseId, UUID userId) {
        CertificateConfig c = configs.find(courseId).orElseGet(() -> CertificateConfig.disabled(courseId));
        CertificateConfig withGrade = new CertificateConfig(courseId, c.participation(), true, c.minAttendancePercent(), c.minGradePercent(),
                c.requireEndorsement());
        CourseGrades.Grade grade = evaluator.evaluate(withGrade, List.of(userId), clock.now()).get(userId).grade();
        return grade == null || !grade.resolved() ? null : grade.percent();
    }

    private static String name(UserAccount a) {
        return a.displayName() == null || a.displayName().isBlank() ? a.username() : a.displayName();
    }

    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }

    private static ZoneId zone(String timezone) {
        if (timezone == null || timezone.isBlank()) return ZoneOffset.UTC;
        try {
            return ZoneId.of(timezone);
        } catch (DateTimeException e) {
            return ZoneOffset.UTC;
        }
    }

    private static LocalDate day(Instant at, ZoneId zone) { return at == null ? null : LocalDate.ofInstant(at, zone); }
}
