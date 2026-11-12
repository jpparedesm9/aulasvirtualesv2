package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.certificate.internal.CertificateEvaluator.ParticipantStatus;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.material.CourseCompletion;
import cloud.aulasvirtuales.lms.material.CourseCompletion.RequiredItem;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Casos de uso del certificado de un curso con sus permisos. Leer la configuración: {@code certificate:issue} o {@code course:update} en
 * el curso; cambiarla: {@code course:update} y el curso escribible (spec frente C §10). «Tu certificado»: solo un estudiante del curso,
 * con cualquier estado de matrícula.
 */
@Service
public class CertificateService {

    /** Configuración para la pantalla de gestión; {@code requiredItems}/{@code requiredAssignments}: obligatorios vivos ahora. */
    public record CertificateSettings(boolean participation, boolean approval, Integer minAttendancePercent, int minGradePercent,
                                      boolean requireEndorsement, int requiredItems, int requiredAssignments, boolean canConfigure) { }

    /** Lo que envía quien configura; {@code minAttendancePercent} nulo = sin mínimo. */
    public record SettingsInput(boolean participation, boolean approval, Integer minAttendancePercent, Integer minGradePercent,
                                boolean requireEndorsement) { }

    /** «Tu certificado»: {@link Disabled} si el curso no tiene ningún tipo activo; si no, {@link MyCertificateStatus}. */
    public sealed interface MyCertificate permits Disabled, MyCertificateStatus { }

    public record Disabled(boolean enabled) implements MyCertificate { }

    /** {@code grade}: nula si el curso no tiene la aprobación activa. */
    public record MyCertificateStatus(boolean enabled, Outcome participation, Outcome approval, int requiredDone, int requiredTotal,
                                      List<PendingItem> pending, AttendanceView attendance, GradeView grade, boolean requireEndorsement,
                                      boolean endorsed) implements MyCertificate { }

    public record PendingItem(UUID itemId, String title) { }

    public record AttendanceView(int held, int attended, Integer percent, Integer minPercent) { }

    public record GradeView(Integer percent, int minPercent, int ungraded, int awaitingSubmission) { }

    private final Courses courses;
    private final Permissions permissions;
    private final Enrollments enrollments;
    private final CourseCompletion completion;
    private final CertificateConfigStore configs;
    private final CertificateEvaluator evaluator;
    private final CertificateClock clock;

    CertificateService(Courses courses, Permissions permissions, Enrollments enrollments, CourseCompletion completion,
                       CertificateConfigStore configs, CertificateEvaluator evaluator, CertificateClock clock) {
        this.courses = courses;
        this.permissions = permissions;
        this.enrollments = enrollments;
        this.completion = completion;
        this.configs = configs;
        this.evaluator = evaluator;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public CertificateSettings settings(UUID courseId) {
        CourseView course = courses.require(courseId);
        UUID me = currentUser();
        boolean editor = permissions.has(me, Capabilities.COURSE_UPDATE, course.nodeId());
        if (!editor && !permissions.has(me, Capabilities.CERTIFICATE_ISSUE, course.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        return view(config(courseId), completion.requiredLiveItems(courseId, clock.now()), editor && !course.readOnly());
    }

    /** Permiso (403), luego periodo cerrado (409), luego valores (422). */
    @Transactional
    public CertificateSettings configure(UUID courseId, SettingsInput in) {
        CourseView course = courses.require(courseId);
        UUID me = currentUser();
        if (!permissions.has(me, Capabilities.COURSE_UPDATE, course.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        course.requireWritable();
        if (in.minGradePercent() == null || !percent(in.minGradePercent())
                || (in.minAttendancePercent() != null && !percent(in.minAttendancePercent()))) {
            throw new DomainException(ErrorCode.CERTIFICATE_INVALID_CONFIG);
        }
        List<RequiredItem> required = completion.requiredLiveItems(courseId, clock.now());
        if (in.approval() && required.stream().noneMatch(i -> i.kind() == ItemKind.ASSIGNMENT)) {
            throw new DomainException(ErrorCode.CERTIFICATE_NO_GRADED_ITEMS);
        }
        CertificateConfig config = new CertificateConfig(courseId, in.participation(), in.approval(), in.minAttendancePercent(),
                in.minGradePercent(), in.requireEndorsement());
        configs.save(config, me);
        return view(config, required, true);
    }

    /** 404 si el curso no existe o quien pregunta no es estudiante del curso (con cualquier estado de matrícula). */
    @Transactional(readOnly = true)
    public MyCertificate myStatus(UUID courseId) {
        courses.require(courseId);
        UUID me = currentUser();
        if (!enrollments.studentIdsAnyState(courseId).contains(me)) throw new DomainException(ErrorCode.NOT_FOUND);
        CertificateConfig config = config(courseId);
        if (!config.enabled()) return new Disabled(false);
        ParticipantStatus s = evaluator.evaluate(config, List.of(me), clock.now()).get(me);
        GradeView grade = s.grade() == null ? null
                : new GradeView(s.grade().percent(), config.minGradePercent(), s.grade().ungraded(), s.grade().awaitingSubmission());
        return new MyCertificateStatus(true, s.participation(), s.approval(), s.requiredDone(), s.requiredTotal(),
                s.pending().stream().map(i -> new PendingItem(i.itemId(), i.title())).toList(),
                new AttendanceView(s.attendance().held(), s.attendance().attended(), s.attendance().percent(), config.minAttendancePercent()),
                grade, config.requireEndorsement(), s.endorsed());
    }

    private CertificateConfig config(UUID courseId) {
        return configs.find(courseId).orElseGet(() -> CertificateConfig.disabled(courseId));
    }

    private static CertificateSettings view(CertificateConfig c, List<RequiredItem> required, boolean canConfigure) {
        int assignments = (int) required.stream().filter(i -> i.kind() == ItemKind.ASSIGNMENT).count();
        return new CertificateSettings(c.participation(), c.approval(), c.minAttendancePercent(), c.minGradePercent(),
                c.requireEndorsement(), required.size(), assignments, canConfigure);
    }

    private static boolean percent(int value) { return value >= 1 && value <= 100; }

    private static UUID currentUser() { return AuthenticatedPrincipal.current().userId(); }
}
