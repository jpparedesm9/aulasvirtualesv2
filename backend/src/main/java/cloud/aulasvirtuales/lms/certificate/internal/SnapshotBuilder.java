package cloud.aulasvirtuales.lms.certificate.internal;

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
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Class: SnapshotBuilder
 *
 * Builds what is printed on a certificate (spec front C §5.3, §6.2) from current data: the person's display name and national ID,
 * the course's name, hours, dates and period, the grade (approval only), the institution's name and language, and the already resolved template. Data
 * the template turns off stays null. It returns at once the renderer's input (with the images) and the snapshot saved in
 * {@code certificate.snapshot} (with the image ids, without their bytes). All printed dates are converted to a day in the platform's
 * zone ({@code app.certificate.zone}), the same for every participant: never the profile's (Ruling 5).
 */
@Component
class SnapshotBuilder {

    /** Current data of the person, the course and the institution, before applying the template. {@code gradePercent}: null if there is no grade. */
    record Facts(String locale, String institutionName, String host, String participantName, String nationalId, String courseName, BigDecimal hours, Instant startAt, Instant endAt, String periodName, Integer gradePercent) { }

    /** The saved snapshot: what was printed, with asset ids instead of images. */
    record Printed(String locale, CertificateType type, String institutionName, String participantName, String nationalId,
                   String courseName, BigDecimal hours, LocalDate startDate, LocalDate endDate, Integer gradePercent, String periodName,
                   LocalDate issuedOn, String code, String verificationUrl, String style, String accentColor, UUID logoAssetId,
                   List<PrintedSignature> signatures, String footer) { }

    record PrintedSignature(UUID assetId, String name, String role) { }

    /** What the renderer receives and the snapshot as JSON. */
    record Built(CertificateSnapshot render, String snapshotJson) { }

    private final Courses courses;
    private final Periods periods;
    private final UserAccounts accounts;
    private final TenantLookup tenants;
    private final CertificateConfigStore configs;
    private final CertificateEvaluator evaluator;
    private final CertificateClock clock;
    private final ObjectMapper json;
    private final ZoneId zone;

    SnapshotBuilder(Courses courses, Periods periods, UserAccounts accounts, TenantLookup tenants, CertificateConfigStore configs,
                    CertificateEvaluator evaluator, CertificateClock clock, ObjectMapper json, CertificateProperties props) {
        this.courses = courses;
        this.periods = periods;
        this.accounts = accounts;
        this.tenants = tenants;
        this.configs = configs;
        this.evaluator = evaluator;
        this.clock = clock;
        this.json = json;
        this.zone = props.zoneId();
    }

    /** For a new issuance: the grade is the official one as of now. 404 if the course does not exist or the person is not an account of the institution. */
    @Transactional(readOnly = true)
    Facts facts(UUID courseId, UUID userId, CertificateType type) {
        return facts(courseId, userId, type, () -> gradePercent(courseId, userId));
    }

    /**
     * For regenerating: current data except the grade, which is the one printed at issuance ({@code printedGrade}, from the saved snapshot; null if
     * none was printed). An issued certificate does not change its grade (spec front E §10 ★, Ruling 33); a corrected grade is reflected by
     * revoking and issuing again.
     */
    @Transactional(readOnly = true)
    Facts regenerationFacts(UUID courseId, UUID userId, CertificateType type, Integer printedGrade) {
        return facts(courseId, userId, type, () -> printedGrade);
    }

    private Facts facts(UUID courseId, UUID userId, CertificateType type, Supplier<Integer> grade) {
        CourseView course = courses.require(courseId);
        UUID tenantId = TenantContext.require();
        UserAccount person = accounts.findById(userId).filter(u -> tenantId.equals(u.tenantId()))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        TenantInfo tenant = tenants.require();
        String period = course.periodId() == null ? null : periods.find(course.periodId()).map(PeriodRef::name).orElse(null);
        return new Facts(tenant.defaultLocale() == null ? "es" : tenant.defaultLocale(), tenant.name(), tenant.primaryHostname(),
                name(person), blankToNull(person.nationalId()), course.fullName(), course.hours(),
                course.startAt(), course.endAt(), period, type == CertificateType.APPROVAL ? grade.get() : null);
    }

    /** Applies the template to the data: what it turns off is neither printed nor saved. */
    Built build(Facts f, ResolvedTemplate tpl, CertificateType type, String code, Instant issuedAt) {
        String url = "https://" + f.host() + "/verificar/" + code;
        String nationalId = tpl.showNationalId() ? f.nationalId() : null;
        BigDecimal hours = tpl.showHours() ? f.hours() : null;
        LocalDate start = tpl.showDates() ? day(f.startAt()) : null;
        LocalDate end = tpl.showDates() ? day(f.endAt()) : null;
        Integer grade = tpl.showGrade() && type == CertificateType.APPROVAL ? f.gradePercent() : null;
        String period = tpl.showPeriod() ? f.periodName() : null;
        LocalDate issuedOn = day(issuedAt);

        CertificateSnapshot render = new CertificateSnapshot(f.locale(), type.name(), f.institutionName(), f.participantName(), nationalId,
                f.courseName(), hours, start, end, grade, period, issuedOn, code, url, tpl.style(), tpl.accentColor(), tpl.logo(),
                tpl.signatures().stream().map(s -> new CertificateSnapshot.Signature(s.image(), s.name(), s.role())).toList(),
                tpl.footerText());
        Printed printed = new Printed(f.locale(), type, f.institutionName(), f.participantName(), nationalId, f.courseName(), hours, start,
                end, grade, period, issuedOn, code, url, tpl.style().name(), tpl.accentColor(), tpl.logoAssetId(),
                tpl.signatures().stream().map(s -> new PrintedSignature(s.assetId(), s.name(), s.role())).toList(), tpl.footerText());
        return new Built(render, json.writeValueAsString(printed));
    }

    /**
     * The grade with which approval is printed: the grader's official one, only if it is definitive and exists (otherwise it is not printed). The
     * certificate never prints a grade the student does not see (spec front E §5).
     */
    private Integer gradePercent(UUID courseId, UUID userId) {
        CertificateConfig c = configs.find(courseId).orElseGet(() -> CertificateConfig.disabled(courseId));
        CertificateConfig withGrade = new CertificateConfig(courseId, c.participation(), true, c.minAttendancePercent(), c.minGradePercent(),
                c.requireEndorsement());
        CertificateRules.Grade grade = evaluator.evaluate(withGrade, List.of(userId), clock.now()).get(userId).grade();
        return grade == null || !grade.definitive() ? null : grade.percent();
    }

    private static String name(UserAccount a) {
        return a.displayName() == null || a.displayName().isBlank() ? a.username() : a.displayName();
    }

    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }

    private LocalDate day(Instant at) { return at == null ? null : LocalDate.ofInstant(at, zone); }
}
