package cloud.aulasvirtuales.lms.enrollment.internal.web;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.access.RoleView;
import cloud.aulasvirtuales.lms.enrollment.internal.EnrolmentCsv;
import cloud.aulasvirtuales.lms.enrollment.internal.EnrollmentService;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.EnrolMethod;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.Enrollment;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.web.PageResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenant")
public class EnrollmentController {

    public record MethodDto(UUID id, EnrolMethod.Type type, String name, boolean enabled, String roleCode, Long periodSeconds,
                            Instant availableFrom, Instant availableTo, boolean hasKey, Integer maxEnrolled, UUID cohortId,
                            EnrolMethod.Action expiryAction, EnrolMethod.Action removedAction) {
        static MethodDto of(EnrolMethod m) {
            return new MethodDto(m.getId(), m.getType(), m.getName(), m.isEnabled(), m.getRoleCode(), m.getPeriodSeconds(),
                    m.getAvailableFrom(), m.getAvailableTo(), m.getKeyHash() != null, m.getMaxEnrolled(), m.getCohortId(),
                    m.getExpiryAction(), m.getRemovedAction());
        }
    }
    /** {@code key}: vacío = quitar la clave; {@code periodSeconds}/{@code maxEnrolled}: 0 = sin límite. */
    public record MethodBody(EnrolMethod.Type type, @Size(max = 200) String name, String roleCode, Long periodSeconds,
                             Instant availableFrom, Instant availableTo, Boolean clearAvailability, @Size(max = 200) String key,
                             Integer maxEnrolled, UUID cohortId, EnrolMethod.Action expiryAction, EnrolMethod.Action removedAction,
                             Boolean enabled) {
        EnrollmentService.MethodSpec spec() {
            return new EnrollmentService.MethodSpec(type, name, roleCode, periodSeconds, availableFrom, availableTo, key, maxEnrolled,
                    cohortId, expiryAction, removedAction, enabled, Boolean.TRUE.equals(clearAvailability));
        }
    }

    public record UserRef(UUID id, String displayName, String username, String email) {
        static UserRef of(UserAccount u) { return new UserRef(u.id(), u.displayName(), u.username(), u.email()); }
    }
    public record ParticipantDto(UUID enrollmentId, UserRef user, String roleCode, Enrollment.Status status, boolean effective,
                                 Instant startsAt, Instant endsAt, UUID methodId, EnrolMethod.Type methodType, String methodName,
                                 Instant createdAt) {
        static ParticipantDto of(EnrollmentService.Participant p) {
            Enrollment e = p.enrollment();
            return new ParticipantDto(e.getId(), UserRef.of(p.user()), e.getRoleCode(), e.getStatus(), e.isEffective(), e.getStartsAt(),
                    e.getEndsAt(), e.getMethodId(), p.method() == null ? null : p.method().getType(),
                    p.method() == null ? null : p.method().getName(), e.getCreatedAt());
        }
    }
    public record EnrollmentDto(UUID id, UUID userId, String roleCode, Enrollment.Status status, boolean effective, Instant startsAt, Instant endsAt) {
        static EnrollmentDto of(Enrollment e) {
            return new EnrollmentDto(e.getId(), e.getUserId(), e.getRoleCode(), e.getStatus(), e.isEffective(), e.getStartsAt(), e.getEndsAt());
        }
    }
    public record EnrolBody(@NotEmpty @Size(max = 500) List<UUID> userIds, String roleCode, Instant startsAt, Instant endsAt, Boolean suspended) { }
    public record PatchEnrollment(Boolean suspended, String roleCode, Instant startsAt, Instant endsAt, Boolean clearStart, Boolean clearEnd) { }
    public record EnrollableUser(UserRef user, boolean enrolled) { }
    public record SelfEnrolBody(UUID methodId, @Size(max = 200) String key) { }
    public record RoleDto(String code, String name, String archetype) { }
    public record MyCourseDto(cloud.aulasvirtuales.lms.catalog.CourseView course, List<String> roles, Instant endsAt) { }
    public record ImportBody(@NotEmpty @Size(max = 5000) List<ImportRowBody> rows) { }
    public record ImportRowBody(String login, String role, Instant start, Instant end) { }

    private final EnrollmentService enrollment;
    private final Permissions permissions;

    public EnrollmentController(EnrollmentService enrollment, Permissions permissions) {
        this.enrollment = enrollment;
        this.permissions = permissions;
    }

    // ---- roles de curso y «mis cursos»

    @GetMapping("/course-roles")
    public List<RoleDto> courseRoles() {
        return permissions.courseRoles().stream().map(r -> new RoleDto(r.code(), r.name(), r.archetype())).toList();
    }

    @GetMapping("/me/courses")
    public List<MyCourseDto> myCourses() {
        return enrollment.myCourses().stream().map(m -> new MyCourseDto(m.course(), m.roles(), m.endsAt())).toList();
    }

    // ---- métodos de matrícula

    @GetMapping("/courses/{courseId}/enrol-methods")
    public List<MethodDto> methods(@PathVariable UUID courseId) {
        return enrollment.listMethods(courseId).stream().map(MethodDto::of).toList();
    }

    @PostMapping("/courses/{courseId}/enrol-methods")
    @ResponseStatus(HttpStatus.CREATED)
    public MethodDto createMethod(@PathVariable UUID courseId, @Valid @RequestBody MethodBody b) {
        return MethodDto.of(enrollment.createMethod(courseId, b.spec()));
    }

    @PatchMapping("/courses/{courseId}/enrol-methods/{methodId}")
    public MethodDto patchMethod(@PathVariable UUID courseId, @PathVariable UUID methodId, @Valid @RequestBody MethodBody b) {
        return MethodDto.of(enrollment.updateMethod(courseId, methodId, b.spec()));
    }

    @DeleteMapping("/courses/{courseId}/enrol-methods/{methodId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteMethod(@PathVariable UUID courseId, @PathVariable UUID methodId) {
        enrollment.deleteMethod(courseId, methodId);
    }

    // ---- participantes y matrícula manual

    @GetMapping("/courses/{courseId}/participants")
    public PageResponse<ParticipantDto> participants(@PathVariable UUID courseId, @RequestParam(required = false) String role,
                                                     @RequestParam(required = false) Enrollment.Status status,
                                                     @RequestParam(required = false) String query,
                                                     @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        List<ParticipantDto> all = enrollment.participants(courseId, role, status, query).stream().map(ParticipantDto::of).toList();
        int s = Math.max(1, Math.min(size, 200));
        int p = Math.max(0, page);
        int from = Math.min(all.size(), p * s);
        return new PageResponse<>(all.subList(from, Math.min(all.size(), from + s)), all.size(), p, s);
    }

    @GetMapping("/courses/{courseId}/enrollable-users")
    public List<EnrollableUser> enrollable(@PathVariable UUID courseId, @RequestParam(defaultValue = "") String query) {
        List<EnrollableUser> out = new ArrayList<>();
        enrollment.enrollableUsers(courseId, query).forEach((u, enrolled) -> out.add(new EnrollableUser(UserRef.of(u), enrolled)));
        return out;
    }

    @PostMapping("/courses/{courseId}/enrollments")
    @ResponseStatus(HttpStatus.CREATED)
    public List<EnrollmentDto> enrol(@PathVariable UUID courseId, @Valid @RequestBody EnrolBody b) {
        return b.userIds().stream().distinct()
                .map(uid -> enrollment.enrol(courseId, uid, b.roleCode(), b.startsAt(), b.endsAt(), Boolean.TRUE.equals(b.suspended())))
                .map(EnrollmentDto::of).toList();
    }

    @PatchMapping("/courses/{courseId}/enrollments/{enrollmentId}")
    public EnrollmentDto patchEnrollment(@PathVariable UUID courseId, @PathVariable UUID enrollmentId, @RequestBody PatchEnrollment b) {
        return EnrollmentDto.of(enrollment.updateEnrollment(courseId, enrollmentId, b.suspended(), b.roleCode(), b.startsAt(), b.endsAt(),
                Boolean.TRUE.equals(b.clearStart()), Boolean.TRUE.equals(b.clearEnd())));
    }

    @DeleteMapping("/courses/{courseId}/enrollments/{enrollmentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unenrol(@PathVariable UUID courseId, @PathVariable UUID enrollmentId) {
        enrollment.unenrol(courseId, enrollmentId);
    }

    // ---- importación masiva (CSV o JSON); dryRun = vista previa sin escribir

    @PostMapping(value = "/courses/{courseId}/enrollments/import", consumes = {"text/csv", MediaType.TEXT_PLAIN_VALUE})
    public List<EnrollmentService.ImportResult> importCsv(@PathVariable UUID courseId, @RequestParam(defaultValue = "false") boolean dryRun,
                                                          @RequestBody String csv) {
        if (csv.length() > 2_000_000) throw new DomainException(ErrorCode.VALIDATION);
        return enrollment.importRows(courseId, EnrolmentCsv.parse(csv), dryRun);
    }

    @PostMapping(value = "/courses/{courseId}/enrollments/import", consumes = MediaType.APPLICATION_JSON_VALUE)
    public List<EnrollmentService.ImportResult> importJson(@PathVariable UUID courseId, @RequestParam(defaultValue = "false") boolean dryRun,
                                                           @Valid @RequestBody ImportBody b) {
        List<EnrolmentCsv.Row> rows = new ArrayList<>();
        int line = 1;
        for (ImportRowBody r : b.rows()) {
            String login = r.login() == null ? "" : r.login().trim();
            rows.add(new EnrolmentCsv.Row(line++, login, r.role() == null || r.role().isBlank() ? null : r.role().trim(), r.start(), r.end(),
                    login.isEmpty() ? "login is required" : null));
        }
        return enrollment.importRows(courseId, rows, dryRun);
    }

    // ---- autoservicio

    @GetMapping("/courses/{courseId}/self-enrol")
    public List<EnrollmentService.SelfOption> selfOptions(@PathVariable UUID courseId) {
        return enrollment.selfOptions(courseId);
    }

    @PostMapping("/courses/{courseId}/self-enrol")
    public EnrollmentDto selfEnrol(@PathVariable UUID courseId, @Valid @RequestBody(required = false) SelfEnrolBody b) {
        return EnrollmentDto.of(enrollment.selfEnrol(courseId, b == null ? null : b.methodId(), b == null ? null : b.key()));
    }

    @DeleteMapping("/courses/{courseId}/self-enrol")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void selfUnenrol(@PathVariable UUID courseId) { enrollment.selfUnenrol(courseId); }
}
