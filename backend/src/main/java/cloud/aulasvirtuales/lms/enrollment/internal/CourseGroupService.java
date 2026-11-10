package cloud.aulasvirtuales.lms.enrollment.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.access.RoleView;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.CourseGroup;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.CourseGroupMember;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.Enrollment;
import cloud.aulasvirtuales.lms.enrollment.internal.repo.CourseGroupMemberRepository;
import cloud.aulasvirtuales.lms.enrollment.internal.repo.CourseGroupRepository;
import cloud.aulasvirtuales.lms.enrollment.internal.repo.EnrollmentRepository;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Paralelos de un curso: alta, edición y baja, y quién pertenece a cada uno.
 * Un estudiante tiene como mucho un paralelo por curso; un docente (alguna matrícula suya en el curso con rol de arquetipo
 * EDITING_TEACHER o TEACHER) acumula los que haga falta.
 */
@Service
@Transactional
public class CourseGroupService {

    public static final String ADDED = "ADDED";
    public static final String MOVED = "MOVED";
    public static final String ALREADY = "ALREADY";
    public static final String NOT_ENROLLED = "NOT_ENROLLED";
    public static final String PROTECTED = "PROTECTED";

    /** Una pertenencia con la persona y si ejerce de docente (matrícula vigente con rol docente). */
    public record Member(UserAccount user, boolean teaching, CourseGroupMember.Source source) { }
    public record MemberResult(UUID userId, String outcome) { }
    /** Personas con matrícula vigente del paralelo, por rol. */
    public record Counts(int students, int teachers) { public static final Counts ZERO = new Counts(0, 0); }

    private final CourseGroupRepository groups;
    private final CourseGroupMemberRepository members;
    private final EnrollmentRepository enrollments;
    private final UserAccounts accounts;
    private final Courses courses;
    private final Permissions permissions;

    public CourseGroupService(CourseGroupRepository groups, CourseGroupMemberRepository members, EnrollmentRepository enrollments,
                              UserAccounts accounts, Courses courses, Permissions permissions) {
        this.groups = groups;
        this.members = members;
        this.enrollments = enrollments;
        this.accounts = accounts;
        this.courses = courses;
        this.permissions = permissions;
    }

    @Transactional(readOnly = true)
    public List<CourseGroup> list(UUID courseId) {
        CourseView c = courses.require(courseId);
        require(Capabilities.ENROL_VIEW, c);
        return groups.findByCourseIdOrderBySortOrderAscNameAsc(courseId);
    }

    public CourseGroup create(UUID courseId, String name, String idNumber, String description) {
        CourseView c = courses.require(courseId);
        require(Capabilities.GROUP_MANAGE, c);
        String number = blankToNull(idNumber);
        checkName(courseId, name.trim(), null);
        checkIdNumber(courseId, number, null);
        return groups.saveAndFlush(new CourseGroup(courseId, name.trim(), number, description));
    }

    public CourseGroup update(UUID courseId, UUID groupId, String name, String idNumber, String description) {
        CourseView c = courses.require(courseId);
        require(Capabilities.GROUP_MANAGE, c);
        CourseGroup g = find(courseId, groupId);
        if (name != null) {
            String trimmed = name.trim();
            if (trimmed.isEmpty()) throw new DomainException(ErrorCode.VALIDATION);
            checkName(courseId, trimmed, g.getId());
            g.setName(trimmed);
        }
        if (idNumber != null) {
            String number = blankToNull(idNumber);
            checkIdNumber(courseId, number, g.getId());
            g.setIdNumber(number);
        }
        if (description != null) g.setDescription(description);
        return groups.saveAndFlush(g);
    }

    /** Borra el paralelo; sus pertenencias caen en cascada y los métodos de matrícula que lo apuntaban quedan sin paralelo. */
    public void delete(UUID courseId, UUID groupId) {
        CourseView c = courses.require(courseId);
        require(Capabilities.GROUP_MANAGE, c);
        groups.delete(find(courseId, groupId));
        groups.flush();
    }

    // ================================================================== pertenencia

    /** Personas del paralelo. Una sola consulta de usuarios y una de matrículas para toda la lista. */
    @Transactional(readOnly = true)
    public List<Member> members(UUID courseId, UUID groupId) {
        CourseView c = courses.require(courseId);
        require(Capabilities.ENROL_VIEW, c);
        find(courseId, groupId);
        List<CourseGroupMember> rows = members.findByGroupId(groupId);
        List<UUID> userIds = rows.stream().map(CourseGroupMember::getUserId).toList();
        Map<UUID, UserAccount> users = accounts.findAllById(userIds).stream().collect(Collectors.toMap(UserAccount::id, Function.identity()));
        Set<UUID> teaching = teachingUsers(effective(enrollments.findByCourseIdAndUserIdIn(courseId, userIds)));
        return rows.stream().filter(m -> users.containsKey(m.getUserId()))
                .map(m -> new Member(users.get(m.getUserId()), teaching.contains(m.getUserId()), m.getSourceType()))
                .sorted(Comparator.comparing((Member m) -> m.user().displayName().toLowerCase()).thenComparing(m -> m.user().id()))
                .toList();
    }

    /** Estudiantes y docentes vigentes de cada paralelo del curso (los suspendidos conservan la fila pero no cuentan). */
    @Transactional(readOnly = true)
    public Map<UUID, Counts> counts(UUID courseId) {
        CourseView c = courses.require(courseId);
        require(Capabilities.ENROL_VIEW, c);
        List<Enrollment> live = effective(enrollments.findByCourseId(courseId));
        Set<UUID> teaching = teachingUsers(live);
        Set<UUID> effectiveUsers = live.stream().map(Enrollment::getUserId).collect(Collectors.toSet());
        Map<UUID, int[]> acc = new HashMap<>();
        for (CourseGroupMember m : members.findByCourseId(courseId)) {
            if (!effectiveUsers.contains(m.getUserId())) continue;
            acc.computeIfAbsent(m.getGroupId(), k -> new int[2])[teaching.contains(m.getUserId()) ? 1 : 0]++;
        }
        return acc.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e -> new Counts(e.getValue()[0], e.getValue()[1])));
    }

    public static Counts countsOf(Map<UUID, Counts> counts, UUID groupId) { return counts.getOrDefault(groupId, Counts.ZERO); }

    /** Pone a las personas en el paralelo. Un estudiante se mueve desde su paralelo anterior; un docente acumula. */
    public List<MemberResult> addMembers(UUID courseId, UUID groupId, Collection<UUID> userIds) {
        CourseView c = courses.require(courseId);
        require(Capabilities.GROUP_MANAGE, c);
        find(courseId, groupId);
        List<UUID> ids = userIds.stream().distinct().toList();
        Map<UUID, List<Enrollment>> byUser = enrollments.findByCourseIdAndUserIdIn(courseId, ids).stream()
                .collect(Collectors.groupingBy(Enrollment::getUserId));
        Set<String> teacherRoles = teacherRoles();
        Map<UUID, List<CourseGroupMember>> current = members.findByCourseIdAndUserIdIn(courseId, ids).stream()
                .collect(Collectors.groupingBy(CourseGroupMember::getUserId));
        List<MemberResult> out = new ArrayList<>();
        for (UUID userId : ids) {
            out.add(new MemberResult(userId, addOne(courseId, groupId, userId, byUser.get(userId), teacherRoles, current.getOrDefault(userId, List.of()))));
        }
        return out;
    }

    private String addOne(UUID courseId, UUID groupId, UUID userId, List<Enrollment> enrolments, Set<String> teacherRoles,
                          List<CourseGroupMember> current) {
        if (enrolments == null || enrolments.isEmpty()) return NOT_ENROLLED;
        if (current.stream().anyMatch(m -> m.getGroupId().equals(groupId))) return ALREADY;
        boolean teacher = enrolments.stream().anyMatch(e -> teacherRoles.contains(e.getRoleCode()));
        boolean moved = false;
        if (!teacher && !current.isEmpty()) {
            if (current.stream().anyMatch(m -> m.getSourceType() == CourseGroupMember.Source.ENROL)) return PROTECTED;
            members.deleteAll(current);
            members.flush();
            moved = true;
        }
        members.saveAndFlush(new CourseGroupMember(groupId, courseId, userId, CourseGroupMember.Source.MANUAL, null));
        return moved ? MOVED : ADDED;
    }

    /** Quita una pertenencia puesta a mano; la que viene de un método de matrícula solo cae con él. */
    public void removeMember(UUID courseId, UUID groupId, UUID userId) {
        CourseView c = courses.require(courseId);
        require(Capabilities.GROUP_MANAGE, c);
        find(courseId, groupId);
        CourseGroupMember m = members.findByGroupIdAndUserId(groupId, userId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (m.getSourceType() == CourseGroupMember.Source.ENROL) throw new DomainException(ErrorCode.GROUP_MEMBERSHIP_PROTECTED);
        members.delete(m);
        members.flush();
    }

    /**
     * Llamado por la matrícula tras borrar filas (y volcarlas): quien ya no tiene ninguna matrícula en el curso pierde sus
     * pertenencias; quien conserva otra (por ejemplo manual y por cohorte) mantiene su paralelo.
     */
    void onEnrollmentsRemoved(UUID courseId, Collection<UUID> userIds) {
        if (userIds.isEmpty()) return;
        Set<UUID> still = enrollments.findByCourseIdAndUserIdIn(courseId, userIds).stream().map(Enrollment::getUserId).collect(Collectors.toSet());
        List<UUID> gone = userIds.stream().distinct().filter(u -> !still.contains(u)).toList();
        if (gone.isEmpty()) return;
        members.deleteAll(members.findByCourseIdAndUserIdIn(courseId, gone));
        members.flush();
    }

    private Set<String> teacherRoles() {
        return permissions.courseRoles().stream().filter(r -> "EDITING_TEACHER".equals(r.archetype()) || "TEACHER".equals(r.archetype()))
                .map(RoleView::code).collect(Collectors.toSet());
    }

    private static List<Enrollment> effective(List<Enrollment> all) { return all.stream().filter(Enrollment::isEffective).toList(); }

    /** Quienes tienen una matrícula vigente con rol docente. */
    private Set<UUID> teachingUsers(List<Enrollment> effectiveEnrolments) {
        Set<String> roles = teacherRoles();
        return effectiveEnrolments.stream().filter(e -> roles.contains(e.getRoleCode())).map(Enrollment::getUserId).collect(Collectors.toSet());
    }

    private CourseGroup find(UUID courseId, UUID groupId) {
        return groups.findByIdAndCourseId(groupId, courseId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    private void checkName(UUID courseId, String name, UUID selfId) {
        if (groups.findByCourseIdAndNameIgnoreCase(courseId, name).filter(o -> !o.getId().equals(selfId)).isPresent()) {
            throw new DomainException(ErrorCode.GROUP_NAME_TAKEN);
        }
    }

    private void checkIdNumber(UUID courseId, String number, UUID selfId) {
        if (number != null && groups.findByCourseIdAndIdNumber(courseId, number).filter(o -> !o.getId().equals(selfId)).isPresent()) {
            throw new DomainException(ErrorCode.GROUP_ID_NUMBER_TAKEN);
        }
    }

    private void require(String capability, CourseView c) {
        if (!permissions.has(AuthenticatedPrincipal.current().userId(), capability, c.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
    }

    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}
