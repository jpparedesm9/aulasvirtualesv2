package cloud.aulasvirtuales.lms.enrollment.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.access.RoleView;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.enrollment.GroupRef;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.CourseGroup;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.CourseGroupMember;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.EnrolMethod;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.Enrollment;
import cloud.aulasvirtuales.lms.enrollment.internal.repo.CourseGroupMemberRepository;
import cloud.aulasvirtuales.lms.enrollment.internal.repo.CourseGroupRepository;
import cloud.aulasvirtuales.lms.enrollment.internal.repo.EnrolMethodRepository;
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
 * Class: CourseGroupService
 *
 * Paralelos de un curso: alta, edición y baja, y quién pertenece a cada uno.
 *
 * Un estudiante tiene como mucho un paralelo por curso; un docente (alguna matrícula suya en el curso con rol de arquetipo
 * EDITING_TEACHER o TEACHER) acumula los que haga falta. Cada pertenencia tiene un origen: MANUAL (puesta a mano) o ENROL (la
 * dicta el paralelo de destino de un método de matrícula); la segunda solo cae con su método.
 *
 * About:
 *
 *    - Gestionar exige {@code group:manage}, no estar restringido a los propios paralelos y que el curso no sea de solo lectura
 *      ({@link #requireManage}).
 *    - Resultados de {@link #place}: {@link #ADDED}, {@link #MOVED}, {@link #ALREADY}, {@link #NOT_ENROLLED} y {@link #PROTECTED}.
 */
@Service
@Transactional
public class CourseGroupService {

    public static final String ADDED = "ADDED";
    public static final String MOVED = "MOVED";
    public static final String ALREADY = "ALREADY";
    public static final String NOT_ENROLLED = "NOT_ENROLLED";
    public static final String PROTECTED = "PROTECTED";

    /** Una pertenencia con la persona y si ejerce de docente (alguna matrícula suya en el curso con rol docente, de cualquier estado). */
    public record Member(UserAccount user, boolean teaching, CourseGroupMember.Source source) { }
    public record MemberResult(UUID userId, String outcome) { }
    /** Personas con matrícula vigente del paralelo, por rol. */
    public record Counts(int students, int teachers) { public static final Counts ZERO = new Counts(0, 0); }

    private final CourseGroupRepository groups;
    private final CourseGroupMemberRepository members;
    private final EnrollmentRepository enrollments;
    private final EnrolMethodRepository methods;
    private final UserAccounts accounts;
    private final Courses courses;
    private final Permissions permissions;
    private final CourseGroups courseGroups;
    private final CourseGroupQueries queries;

    public CourseGroupService(CourseGroupRepository groups, CourseGroupMemberRepository members, EnrollmentRepository enrollments,
                              EnrolMethodRepository methods, UserAccounts accounts, Courses courses, Permissions permissions, CourseGroupQueries queries) {
        this.groups = groups;
        this.members = members;
        this.enrollments = enrollments;
        this.methods = methods;
        this.accounts = accounts;
        this.courses = courses;
        this.permissions = permissions;
        this.queries = queries;
        this.courseGroups = queries;
    }

    /** Un paralelo con sus recuentos. */
    public record Listed(CourseGroup group, Counts counts) { }

    /** Paralelos que ve quien llama, cada uno con sus recuentos (los ajenos a un restringido ni aparecen ni se cuentan). */
    @Transactional(readOnly = true)
    public List<Listed> listWithCounts(UUID courseId) {
        List<CourseGroup> all = list(courseId);
        Map<UUID, Counts> counts = counts(courseId);
        return all.stream().map(g -> new Listed(g, countsOf(counts, g.getId()))).toList();
    }

    @Transactional(readOnly = true)
    public List<CourseGroup> list(UUID courseId) {
        CourseView c = courses.require(courseId);
        require(Capabilities.ENROL_VIEW, c);
        List<CourseGroup> all = groups.findByCourseIdOrderBySortOrderAscNameAsc(courseId);
        UUID me = AuthenticatedPrincipal.current().userId();
        if (!queries.isRestricted(me, c)) return all;
        Set<UUID> mine = courseGroups.groupsOf(me, courseId).stream().map(GroupRef::id).collect(Collectors.toSet());
        return all.stream().filter(g -> mine.contains(g.getId())).toList();      // los demás se omiten, no se ponen a cero
    }

    /** Paralelos de quien llama. Con matrícula vigente o con {@code enrol:view}; si no, 404 (el curso no existe para esa persona). */
    @Transactional(readOnly = true)
    public List<GroupRef> mine(UUID courseId) {
        CourseView c = courses.require(courseId);
        UUID me = AuthenticatedPrincipal.current().userId();
        if (!enrollments.existsByCourseIdAndUserIdAndEffectiveTrue(courseId, me) && !permissions.has(me, Capabilities.ENROL_VIEW, c.nodeId())) {
            throw new DomainException(ErrorCode.NOT_FOUND);
        }
        return courseGroups.groupsOf(me, courseId);
    }

    public CourseGroup create(UUID courseId, String name, String idNumber, String description) {
        CourseView c = courses.require(courseId);
        requireManage(c);
        c.requireWritable();
        String number = blankToNull(idNumber);
        checkName(courseId, name.trim(), null);
        checkIdNumber(courseId, number, null);
        return groups.saveAndFlush(new CourseGroup(courseId, name.trim(), number, description));
    }

    public CourseGroup update(UUID courseId, UUID groupId, String name, String idNumber, String description) {
        CourseView c = courses.require(courseId);
        requireManage(c);
        c.requireWritable();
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

    /** Borra el paralelo; sus pertenencias caen en cascada, los métodos de matrícula que lo apuntaban quedan sin paralelo y el curso se reconcilia. */
    public void delete(UUID courseId, UUID groupId) {
        CourseView c = courses.require(courseId);
        requireManage(c);
        c.requireWritable();
        groups.delete(find(courseId, groupId));
        groups.flush();
        reconcileTargets(courseId);      // quien tenía este destino pasa al del siguiente método con destino, si lo hay
    }

    // ================================================================== pertenencia

    /** Personas del paralelo. Una sola consulta de usuarios y una de matrículas para toda la lista. */
    @Transactional(readOnly = true)
    public List<Member> members(UUID courseId, UUID groupId) {
        CourseView c = courses.require(courseId);
        require(Capabilities.ENROL_VIEW, c);
        find(courseId, groupId);
        if (!courseGroups.seesGroup(AuthenticatedPrincipal.current().userId(), courseId, groupId)) throw new DomainException(ErrorCode.NOT_FOUND);
        List<CourseGroupMember> rows = members.findByGroupId(groupId);
        List<UUID> userIds = rows.stream().map(CourseGroupMember::getUserId).toList();
        Map<UUID, UserAccount> users = accounts.findAllById(userIds).stream().collect(Collectors.toMap(UserAccount::id, Function.identity()));
        Set<UUID> teaching = teachingUsers(enrollments.findByCourseIdAndUserIdIn(courseId, userIds));
        return rows.stream().filter(m -> users.containsKey(m.getUserId()))
                .map(m -> new Member(users.get(m.getUserId()), teaching.contains(m.getUserId()), m.getSourceType()))
                .sorted(Comparator.comparing((Member m) -> m.user().displayName().toLowerCase()).thenComparing(m -> m.user().id()))
                .toList();
    }

    /** Estudiantes y docentes vigentes de cada paralelo del curso (los suspendidos conservan la fila pero no cuentan). */
    @Transactional(readOnly = true)
    Map<UUID, Counts> counts(UUID courseId) {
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

    /**
     * Function: addMembers
     *
     * Pone a las personas en el paralelo. Un estudiante se mueve desde su paralelo anterior; un docente acumula. Exige permiso de
     * gestionar paralelos y curso escribible.
     */
    public List<MemberResult> addMembers(UUID courseId, UUID groupId, Collection<UUID> userIds) {
        CourseView c = courses.require(courseId);
        requireManage(c);
        c.requireWritable();
        return place(courseId, groupId, userIds);
    }

    /**
     * Function: place
     *
     * Como {@link #addMembers} sin la guarda: la matrícula ya la aplicó ({@link #requirePlacement}) antes de escribir nada.
     *
     * Parameters:
     *
     *    courseId - Curso.
     *    groupId  - Paralelo destino (debe ser del curso).
     *    userIds  - Personas a poner.
     *
     * Returns:
     *
     *    Un resultado por persona: ADDED, MOVED, ALREADY, NOT_ENROLLED o PROTECTED (un estudiante con una pertenencia ENROL en otro
     *    paralelo no se mueve).
     */
    List<MemberResult> place(UUID courseId, UUID groupId, Collection<UUID> userIds) {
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

    /**
     * Function: removeMember
     *
     * Quita una pertenencia puesta a mano; la que viene de un método de matrícula solo cae con él ({@code GROUP_MEMBERSHIP_PROTECTED}).
     */
    public void removeMember(UUID courseId, UUID groupId, UUID userId) {
        CourseView c = courses.require(courseId);
        requireManage(c);
        c.requireWritable();
        find(courseId, groupId);
        CourseGroupMember m = members.findByGroupIdAndUserId(groupId, userId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        removeManual(List.of(m));
    }

    /**
     * Function: clearMemberships
     *
     * Quita todas las pertenencias de la persona en el curso (sin guarda, como {@link #place}); 409 si alguna viene de un método.
     */
    void clearMemberships(UUID courseId, UUID userId) {
        List<CourseGroupMember> rows = members.findByCourseIdAndUserIdIn(courseId, List.of(userId));
        if (!rows.isEmpty()) removeManual(rows);
    }

    private void removeManual(List<CourseGroupMember> rows) {
        if (rows.stream().anyMatch(m -> m.getSourceType() == CourseGroupMember.Source.ENROL)) {
            throw new DomainException(ErrorCode.GROUP_MEMBERSHIP_PROTECTED);
        }
        members.deleteAll(rows);
        members.flush();
    }

    /** Quien escribe paralelos al matricular necesita lo mismo que para añadir a mano: {@code group:manage} sin restricción. */
    void requirePlacement(UUID courseId) { requireManage(courses.require(courseId)); }

    /**
     * Class: Lookup
     *
     * Los paralelos del curso, cargados una vez para resolver por {@code id_number} y, si no, por nombre sin distinguir mayúsculas.
     */
    record Lookup(Map<String, UUID> byIdNumber, Map<String, UUID> byName) {
        Optional<UUID> find(String value) {
            String v = value.trim();
            UUID id = byIdNumber.get(v);
            return Optional.ofNullable(id != null ? id : byName.get(v.toLowerCase(Locale.ROOT)));
        }
    }

    Lookup lookup(UUID courseId) {
        Map<String, UUID> byIdNumber = new HashMap<>();
        Map<String, UUID> byName = new HashMap<>();
        for (CourseGroup g : groups.findByCourseIdOrderBySortOrderAscNameAsc(courseId)) {
            if (g.getIdNumber() != null) byIdNumber.put(g.getIdNumber(), g.getId());
            byName.put(g.getName().toLowerCase(Locale.ROOT), g.getId());
        }
        return new Lookup(byIdNumber, byName);
    }

    /**
     * Function: wouldBeProtected
     *
     * Indica si chocaría poner a esta persona en el paralelo. Mismo criterio que {@link #addOne}: un estudiante con una pertenencia ENROL
     * en otro paralelo no se mueve. Se evalúa con el rol que tendrá su matrícula manual ({@code manualMethodId} con {@code incomingRole}),
     * para anticiparlo sin escribir (vista previa, e importación fila a fila).
     */
    boolean wouldBeProtected(UUID courseId, UUID groupId, UUID userId, UUID manualMethodId, String incomingRole) {
        List<CourseGroupMember> current = members.findByCourseIdAndUserIdIn(courseId, List.of(userId));
        if (current.stream().noneMatch(m -> m.getSourceType() == CourseGroupMember.Source.ENROL)
                || current.stream().anyMatch(m -> m.getGroupId().equals(groupId))) return false;
        Set<String> teacherRoles = teacherRoles();
        boolean teacher = teacherRoles.contains(incomingRole) || enrollments.findByCourseIdAndUserIdIn(courseId, List.of(userId)).stream()
                .anyMatch(e -> !e.getMethodId().equals(manualMethodId) && teacherRoles.contains(e.getRoleCode()));
        return !teacher;
    }

    /**
     * Function: onEnrollmentsRemoved
     *
     * Llamado por la matrícula tras borrar filas (y volcarlas): quien ya no tiene ninguna matrícula en el curso pierde sus pertenencias;
     * quien conserva otra (por ejemplo manual y por cohorte) mantiene su paralelo, salvo que el de un método con destino cambie ahora de
     * manos ({@link #reconcileTargets(UUID, Collection)}).
     */
    void onEnrollmentsRemoved(UUID courseId, Collection<UUID> userIds) {
        if (userIds.isEmpty()) return;
        Set<UUID> still = enrollments.findByCourseIdAndUserIdIn(courseId, userIds).stream().map(Enrollment::getUserId).collect(Collectors.toSet());
        List<UUID> gone = userIds.stream().distinct().filter(u -> !still.contains(u)).toList();
        if (!gone.isEmpty()) {
            members.deleteAll(members.findByCourseIdAndUserIdIn(courseId, gone));
            members.flush();
        }
        if (!still.isEmpty()) reconcileTargets(courseId, still);
    }

    // ================================================================== paralelo de destino de los métodos

    /** El paralelo de destino de un método debe ser de su mismo curso; si no, 422. */
    void requireTarget(UUID courseId, UUID groupId) {
        if (groups.findByIdAndCourseId(groupId, courseId).isEmpty()) throw new DomainException(ErrorCode.VALIDATION);
    }

    void reconcileTargets(UUID courseId, UUID userId) { reconcileTargets(courseId, List.of(userId)); }

    /** Como {@link #reconcileTargets(UUID)}, solo para esas personas: carga todo en bloque, sin consultas por persona. */
    void reconcileTargets(UUID courseId, Collection<UUID> userIds) {
        List<UUID> ids = userIds.stream().distinct().toList();
        if (!ids.isEmpty()) reconcile(courseId, ids);
    }

    /**
     * Function: reconcileTargets
     *
     * Deja la pertenencia ENROL de todas las personas del curso como dicta {@link #reconcile}. Un curso de solo lectura no se toca: la
     * reparación periódica lo salta hasta que se reabra su periodo (las escrituras de usuario que llegan aquí ya respondieron 409 antes).
     */
    void reconcileTargets(UUID courseId) {
        if (courses.isReadOnly(courseId)) return;
        reconcile(courseId, null);
    }

    /**
     * Function: reconcile
     *
     * Única regla de la pertenencia ENROL. Entre las matrículas de la persona cuyo método tiene paralelo de destino manda la del método de
     * menor {@code sort_order} (a igualdad, el más antiguo): la persona queda con una sola pertenencia ENROL, a ese paralelo y con ese
     * método como origen.
     *
     * Un estudiante no conserva otra pertenencia (tampoco una MANUAL); un docente conserva las manuales que no choquen con la del método.
     * Si ninguna matrícula suya tiene destino, no queda ENROL; y quien no es docente y queda con varias pertenencias manuales (era docente
     * de varios paralelos y ya no lo es) conserva solo la más antigua. Una matrícula suspendida cuenta: suspender no saca a nadie de su
     * paralelo.
     *
     * Parameters:
     *
     *    courseId - Curso a reconciliar.
     *    userIds  - Las personas a reconciliar, o {@code null} para todas las del curso.
     */
    private void reconcile(UUID courseId, Collection<UUID> userIds) {
        List<EnrolMethod> ordered = methods.findByCourseIdOrderBySortOrderAscCreatedAtAsc(courseId);
        Map<UUID, Integer> rank = new HashMap<>();
        Map<UUID, EnrolMethod> targeted = new HashMap<>();
        for (EnrolMethod m : ordered) {
            rank.put(m.getId(), rank.size());
            if (m.getGroupId() != null) targeted.put(m.getId(), m);
        }
        List<CourseGroupMember> current = userIds == null ? members.findByCourseId(courseId) : members.findByCourseIdAndUserIdIn(courseId, userIds);
        List<Enrollment> enrolments = targeted.isEmpty() ? List.of()
                : userIds == null ? enrollments.findByCourseId(courseId) : enrollments.findByCourseIdAndUserIdIn(courseId, userIds);
        Map<UUID, List<CourseGroupMember>> currentByUser = current.stream().collect(Collectors.groupingBy(CourseGroupMember::getUserId));
        Map<UUID, List<Enrollment>> enrolByUser = enrolments.stream().collect(Collectors.groupingBy(Enrollment::getUserId));
        Set<String> teacherRoles = targeted.isEmpty() ? Set.of() : teacherRoles();
        Set<UUID> people = new LinkedHashSet<>(currentByUser.keySet());
        people.addAll(enrolByUser.keySet());

        List<CourseGroupMember> toDelete = new ArrayList<>();
        List<CourseGroupMember> toAdd = new ArrayList<>();
        Map<UUID, List<CourseGroupMember>> manualOnly = new LinkedHashMap<>();      // sin destino: las manuales que le quedan
        for (UUID userId : people) {
            List<Enrollment> mine = enrolByUser.getOrDefault(userId, List.of());
            EnrolMethod winner = mine.stream().map(e -> targeted.get(e.getMethodId())).filter(Objects::nonNull)
                    .min(Comparator.comparingInt(m -> rank.get(m.getId()))).orElse(null);
            List<CourseGroupMember> rows = currentByUser.getOrDefault(userId, List.of());
            if (winner == null) {
                rows.stream().filter(r -> r.getSourceType() == CourseGroupMember.Source.ENROL).forEach(toDelete::add);
                List<CourseGroupMember> manual = rows.stream().filter(r -> r.getSourceType() == CourseGroupMember.Source.MANUAL).toList();
                if (manual.size() > 1) manualOnly.put(userId, manual);
                continue;
            }
            boolean teacher = mine.stream().anyMatch(e -> teacherRoles.contains(e.getRoleCode()));
            boolean placed = false;
            for (CourseGroupMember r : rows) {
                if (r.getSourceType() == CourseGroupMember.Source.ENROL) {
                    if (r.getGroupId().equals(winner.getGroupId()) && winner.getId().equals(r.getSourceId())) placed = true;
                    else toDelete.add(r);
                } else if (!teacher || r.getGroupId().equals(winner.getGroupId())) {
                    toDelete.add(r);
                }
            }
            if (!placed) toAdd.add(new CourseGroupMember(winner.getGroupId(), courseId, userId, CourseGroupMember.Source.ENROL, winner.getId()));
        }
        keepOneUnlessTeaching(courseId, manualOnly, toDelete);
        if (!toDelete.isEmpty()) {
            members.deleteAll(toDelete);
            members.flush();     // antes de insertar: puede reponerse la misma pareja (paralelo, persona) con otro origen
        }
        if (!toAdd.isEmpty()) {
            members.saveAll(toAdd);
            members.flush();
        }
    }

    /**
     * De quienes tienen varias pertenencias manuales y ningún método con destino, quien no es docente (ninguna matrícula con rol docente,
     * de cualquier estado) se queda con la más antigua. Una sola consulta de matrículas, solo para esas personas.
     */
    private void keepOneUnlessTeaching(UUID courseId, Map<UUID, List<CourseGroupMember>> several, List<CourseGroupMember> toDelete) {
        if (several.isEmpty()) return;
        Set<UUID> teaching = teachingUsers(enrollments.findByCourseIdAndUserIdIn(courseId, several.keySet()));
        several.forEach((userId, rows) -> {
            if (teaching.contains(userId)) return;
            rows.stream().sorted(Comparator.comparing(CourseGroupMember::getAddedAt).thenComparing(CourseGroupMember::getId)).skip(1)
                    .forEach(toDelete::add);
        });
    }

    private Set<String> teacherRoles() {
        return permissions.courseRoles().stream().filter(r -> "EDITING_TEACHER".equals(r.archetype()) || "TEACHER".equals(r.archetype()))
                .map(RoleView::code).collect(Collectors.toSet());
    }

    private static List<Enrollment> effective(List<Enrollment> all) { return all.stream().filter(Enrollment::isEffective).toList(); }

    /** Quienes tienen alguna de las matrículas dadas con rol docente. */
    private Set<UUID> teachingUsers(List<Enrollment> rows) {
        Set<String> roles = teacherRoles();
        return rows.stream().filter(e -> roles.contains(e.getRoleCode())).map(Enrollment::getUserId).collect(Collectors.toSet());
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

    /**
     * Function: setMode
     *
     * Cambia el modo de paralelos del curso (NONE, VISIBLE o SEPARATE), con la misma guarda que el resto de escrituras de paralelos.
     */
    public String setMode(UUID courseId, String mode) {
        CourseView c = courses.require(courseId);
        requireManage(c);
        c.requireWritable();
        courses.setGroupMode(courseId, mode);
        return mode;
    }

    /**
     * Function: requireManage
     *
     * Gestionar paralelos exige {@code group:manage} y no estar restringido: quien lo está no puede levantarse la restricción.
     */
    private void requireManage(CourseView c) {
        require(Capabilities.GROUP_MANAGE, c);
        if (queries.isRestricted(AuthenticatedPrincipal.current().userId(), c)) throw new DomainException(ErrorCode.FORBIDDEN);
    }

    /**
     * Class: Access
     *
     * Si esta persona puede gestionar paralelos en el curso, y si su vista está limitada a los suyos.
     */
    public record Access(boolean canManage, boolean restricted) { }

    @Transactional(readOnly = true)
    public Access access(UUID courseId) {
        CourseView c = courses.require(courseId);
        require(Capabilities.ENROL_VIEW, c);
        UUID me = AuthenticatedPrincipal.current().userId();
        boolean restricted = queries.isRestricted(me, c);
        return new Access(!restricted && permissions.has(me, Capabilities.GROUP_MANAGE, c.nodeId()), restricted);
    }

    private void require(String capability, CourseView c) {
        if (!permissions.has(AuthenticatedPrincipal.current().userId(), capability, c.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
    }

    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}
