package cloud.aulasvirtuales.lms.enrollment.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.access.RoleView;
import cloud.aulasvirtuales.lms.catalog.CourseCreated;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.CourseGroups;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.enrollment.GroupRef;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.EnrolMethod;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.Enrollment;
import cloud.aulasvirtuales.lms.enrollment.internal.repo.CohortMemberRepository;
import cloud.aulasvirtuales.lms.enrollment.internal.repo.CohortRepository;
import cloud.aulasvirtuales.lms.enrollment.internal.repo.EnrolMethodRepository;
import cloud.aulasvirtuales.lms.enrollment.internal.repo.EnrollmentRepository;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.security.PasswordHasher;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: EnrollmentService
 *
 * Matrícula al estilo Moodle: el *método* decide cómo se entra al curso (manual, autoservicio, cohorte, membresía) y la *matrícula* es
 * la participación de un usuario, con estado y ventana de fechas. Implementa {@link Enrollments} para los demás módulos.
 *
 * El acceso real lo da un rol de curso asignado en el nodo del curso con origen {@code enrol} y el id de la matrícula como referencia:
 * así cada método limpia solo lo suyo, y el usuario conserva el acceso mientras tenga otra matrícula vigente
 * ({@link #syncRoles} mantiene esa concesión y el indicador {@code effective}).
 *
 * About:
 *
 *    - Las escrituras de usuario exigen permiso y luego la puerta de solo lectura ({@code CourseView.requireWritable}); las rutas del
 *      sistema (cohortes, membresías, reconciliación) no pasan por los permisos de matricular.
 *    - Quien está restringido a sus paralelos no matricula ni importa ({@link #requireEnrolWrite}).
 *    - La clave de autoservicio se verifica fuera de la transacción (Argon2) y el intento se frena por usuario y método
 *      ({@link #throttleKey}); ver {@link SelfEnrolment}.
 */
@Service
@Transactional
public class EnrollmentService implements Enrollments {

    static final String SOURCE = "enrol";
    static final String DEFAULT_ROLE = "student";
    static final String GROUP_NOT_FOUND = "group-not-found";
    static final String GROUP_PROTECTED = "group-membership-protected";
    private static final Logger log = LoggerFactory.getLogger(EnrollmentService.class);
    private static final int MAX_KEY_ATTEMPTS = 20;
    /** Tope de verificaciones de clave (una KDF cada una) por petición de automatrícula. */
    static final int MAX_KEY_CHECKS_PER_REQUEST = 5;

    /**
     * Class: MethodSpec
     *
     * Datos de entrada para crear o editar un método de matrícula. Los campos nulos significan «sin cambio» al editar.
     *
     * About:
     *
     *    - {@code periodSeconds} y {@code maxEnrolled}: 0 los quita (sin duración / sin cupo); negativo es {@code VALIDATION}.
     *    - {@code key}: solo en métodos SELF; cadena vacía quita la clave, si no se guarda su hash.
     *    - {@code clearAvailability} quita la ventana de disponibilidad y {@code clearGroup} el paralelo de destino.
     */
    public record MethodSpec(EnrolMethod.Type type, String name, String roleCode, Long periodSeconds, Instant availableFrom,
                             Instant availableTo, String key, Integer maxEnrolled, UUID cohortId, EnrolMethod.Action expiryAction,
                             EnrolMethod.Action removedAction, Boolean enabled, boolean clearAvailability, UUID groupId, boolean clearGroup) { }

    /**
     * Class: Participant
     *
     * Una fila de la lista de participantes: la matrícula con su usuario, su método y los paralelos de la persona.
     */
    public record Participant(Enrollment enrollment, UserAccount user, EnrolMethod method, List<GroupRef> groups) { }

    /**
     * Class: MyCourse
     *
     * Un curso de «Mis cursos»: el curso, los roles de la persona en él y cuándo termina su acceso (nulo si no vence).
     */
    public record MyCourse(CourseView course, List<String> roles, Instant endsAt) { }

    /**
     * Class: SelfOption
     *
     * Opción de autoservicio que ve quien aún no está matriculado: si exige clave, si está dentro de su ventana ({@code open}), si
     * alcanzó su cupo ({@code full}) y si la persona ya está matriculada por ese método.
     */
    public record SelfOption(UUID methodId, String name, boolean requiresKey, boolean open, boolean full, boolean enrolled,
                             Instant availableFrom, Instant availableTo) { }

    private final EnrolMethodRepository methods;
    private final EnrollmentRepository enrollments;
    private final CohortRepository cohorts;
    private final CohortMemberRepository members;
    private final Courses courses;
    private final Permissions permissions;
    private final UserAccounts accounts;
    private final PasswordHasher hasher;
    private final CourseGroupService groups;
    private final CourseGroupQueries courseGroups;
    private final Cache<String, AtomicInteger> keyFailures = Caffeine.newBuilder().expireAfterWrite(Duration.ofMinutes(10)).maximumSize(50_000).build();

    public EnrollmentService(EnrolMethodRepository methods, EnrollmentRepository enrollments, CohortRepository cohorts,
                             CohortMemberRepository members, Courses courses, Permissions permissions, UserAccounts accounts,
                             PasswordHasher hasher, CourseGroupService groups, CourseGroupQueries courseGroups) {
        this.methods = methods;
        this.enrollments = enrollments;
        this.cohorts = cohorts;
        this.members = members;
        this.courses = courses;
        this.permissions = permissions;
        this.accounts = accounts;
        this.hasher = hasher;
        this.groups = groups;
        this.courseGroups = courseGroups;
    }

    // ================================================================== métodos de matrícula

    /**
     * Function: onCourseCreated
     *
     * Como {@code add_default_instance} de Moodle: cada curso nace con matrícula manual y un autoservicio deshabilitado (rol por defecto
     * {@code student}).
     *
     * Parameters:
     *
     *    event - Evento de curso creado.
     */
    @EventListener
    public void onCourseCreated(CourseCreated event) {
        ensureManualMethod(event.courseId());
        if (methods.findByCourseIdAndType(event.courseId(), EnrolMethod.Type.SELF).isEmpty()) {
            EnrolMethod self = new EnrolMethod(event.courseId(), EnrolMethod.Type.SELF, DEFAULT_ROLE);
            self.setStatus(EnrolMethod.Status.DISABLED);
            self.setSortOrder(10);
            methods.save(self);
        }
    }

    EnrolMethod ensureManualMethod(UUID courseId) {
        return methods.findByCourseIdAndType(courseId, EnrolMethod.Type.MANUAL).stream().findFirst().orElseGet(() -> {
            EnrolMethod m = new EnrolMethod(courseId, EnrolMethod.Type.MANUAL, DEFAULT_ROLE);
            return methods.save(m);
        });
    }

    @Transactional(readOnly = true)
    public List<EnrolMethod> listMethods(UUID courseId) {
        CourseView c = courses.require(courseId);
        require(Capabilities.ENROL_VIEW, c);
        return methods.findByCourseIdOrderBySortOrderAscCreatedAtAsc(courseId);
    }

    /**
     * Function: createMethod
     *
     * Crea un método de matrícula en el curso. Exige {@code enrol:config}; si el método lleva paralelo de destino, también
     * {@code group:manage} sin restricción.
     *
     * Reglas: el tipo MEMBERSHIP no se crea aquí (solo la sincronización de membresías); solo puede haber un método MANUAL por curso; un
     * método COHORT exige una cohorte existente y no se repite la misma cohorte en el curso.
     *
     * Parameters:
     *
     *    courseId - Curso del método.
     *    spec     - Datos del método.
     *
     * Throws:
     *
     *    DomainException con {@code VALIDATION} (tipo ausente o MEMBERSHIP, rol inexistente, cohorte ausente) o {@code CONFLICT}
     *    (segundo MANUAL o cohorte repetida), además de {@code FORBIDDEN} y {@code COURSE_READ_ONLY}.
     */
    public EnrolMethod createMethod(UUID courseId, MethodSpec spec) {
        CourseView c = courses.require(courseId);
        require(Capabilities.ENROL_CONFIG, c);
        requireTargetWrite(courseId, spec);
        c.requireWritable();
        if (spec.type() == null) throw new DomainException(ErrorCode.VALIDATION);
        if (spec.type() == EnrolMethod.Type.MEMBERSHIP) throw new DomainException(ErrorCode.VALIDATION);   // lo crea solo la sincronización de membresías
        String role = spec.roleCode() == null ? DEFAULT_ROLE : spec.roleCode();
        requireCourseRole(role);
        EnrolMethod m = new EnrolMethod(courseId, spec.type(), role);
        if (spec.type() == EnrolMethod.Type.MANUAL && !methods.findByCourseIdAndType(courseId, EnrolMethod.Type.MANUAL).isEmpty()) {
            throw new DomainException(ErrorCode.CONFLICT);
        }
        if (spec.type() == EnrolMethod.Type.COHORT) {
            if (spec.cohortId() == null || !cohorts.existsById(spec.cohortId())) throw new DomainException(ErrorCode.VALIDATION);
            if (methods.findByCohortId(spec.cohortId()).stream().anyMatch(o -> o.getCourseId().equals(courseId))) {
                throw new DomainException(ErrorCode.CONFLICT);
            }
            m.setCohortId(spec.cohortId());
        } else if (spec.cohortId() != null) {
            throw new DomainException(ErrorCode.VALIDATION);
        }
        applySpec(m, spec, true);
        methods.saveAndFlush(m);
        if (m.getType() == EnrolMethod.Type.COHORT) syncCohortMethod(m);
        if (m.getGroupId() != null) groups.reconcileTargets(courseId);
        return m;
    }

    /**
     * Function: updateMethod
     *
     * Edita un método de matrícula. El tipo y la cohorte no se cambian ({@code VALIDATION}) y el método MEMBERSHIP está protegido
     * ({@code ENROLMENT_PROTECTED}). Si cambia el estado habilitado se reevalúan los roles de todas sus matrículas, y si cambia el
     * paralelo de destino se reconcilian los paralelos del curso.
     *
     * Parameters:
     *
     *    courseId - Curso del método.
     *    methodId - Método a editar.
     *    spec     - Cambios; los campos nulos no se tocan.
     */
    public EnrolMethod updateMethod(UUID courseId, UUID methodId, MethodSpec spec) {
        CourseView c = courses.require(courseId);
        require(Capabilities.ENROL_CONFIG, c);
        requireTargetWrite(courseId, spec);
        c.requireWritable();
        EnrolMethod m = methods.findByIdAndCourseId(methodId, courseId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (m.getType() == EnrolMethod.Type.MEMBERSHIP) throw new DomainException(ErrorCode.ENROLMENT_PROTECTED);
        if (spec.type() != null && spec.type() != m.getType()) throw new DomainException(ErrorCode.VALIDATION);
        if (spec.cohortId() != null && !spec.cohortId().equals(m.getCohortId())) throw new DomainException(ErrorCode.VALIDATION);
        if (spec.roleCode() != null) requireCourseRole(spec.roleCode());
        boolean wasEnabled = m.isEnabled();
        UUID wasGroup = m.getGroupId();
        applySpec(m, spec, false);
        methods.saveAndFlush(m);
        if (wasEnabled != m.isEnabled()) {
            for (Enrollment e : enrollments.findByMethodId(m.getId())) syncRoles(e, m, c.nodeId(), false);
        }
        if (!Objects.equals(wasGroup, m.getGroupId())) groups.reconcileTargets(courseId);
        return m;
    }

    public void deleteMethod(UUID courseId, UUID methodId) {
        CourseView c = courses.require(courseId);
        require(Capabilities.ENROL_CONFIG, c);
        c.requireWritable();
        EnrolMethod m = methods.findByIdAndCourseId(methodId, courseId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (m.getType() == EnrolMethod.Type.MEMBERSHIP) throw new DomainException(ErrorCode.ENROLMENT_PROTECTED);
        removeMethod(m, c.nodeId());
    }

    /**
     * Function: removeMethod
     *
     * Borra el método y revoca los roles de todas sus matrículas (las filas caen por ON DELETE CASCADE).
     */
    void removeMethod(EnrolMethod m, long courseNodeId) {
        for (Enrollment e : enrollments.findByMethodId(m.getId())) {
            if (e.isEffective()) permissions.unassignRole(e.getUserId(), courseNodeId, SOURCE, e.getId().toString());
        }
        List<Enrollment> rows = enrollments.findByMethodId(m.getId());
        List<UUID> userIds = rows.stream().map(Enrollment::getUserId).toList();
        enrollments.deleteAll(rows);
        enrollments.flush();
        methods.delete(m);
        methods.flush();
        groups.onEnrollmentsRemoved(m.getCourseId(), userIds);
    }

    /**
     * Function: requireCohortCoursesWritable
     *
     * Borrar una cohorte da de baja a sus miembros de cada curso al que está conectada: se rechaza si alguno es de solo lectura.
     */
    void requireCohortCoursesWritable(UUID cohortId) {
        Set<UUID> courseIds = methods.findByCohortId(cohortId).stream().map(EnrolMethod::getCourseId).collect(Collectors.toSet());
        if (!courseIds.isEmpty() && !courses.readOnlyAmong(courseIds).isEmpty()) throw new DomainException(ErrorCode.COURSE_READ_ONLY);
    }

    void removeMethodsOfCohort(UUID cohortId) {
        for (EnrolMethod m : methods.findByCohortId(cohortId)) {
            removeMethod(m, courses.require(m.getCourseId()).nodeId());
        }
    }

    private void applySpec(EnrolMethod m, MethodSpec s, boolean creating) {
        applyTarget(m, s);
        if (s.name() != null) m.setName(s.name().trim());
        if (s.roleCode() != null) m.setRoleCode(s.roleCode());
        if (s.periodSeconds() != null) {
            if (s.periodSeconds() < 0) throw new DomainException(ErrorCode.VALIDATION);
            m.setPeriodSeconds(s.periodSeconds() == 0 ? null : s.periodSeconds());
        }
        if (s.clearAvailability()) {
            m.setWindow(null, null);
        } else if (s.availableFrom() != null || s.availableTo() != null) {
            Instant from = s.availableFrom() != null ? s.availableFrom() : m.getAvailableFrom();
            Instant to = s.availableTo() != null ? s.availableTo() : m.getAvailableTo();
            if (from != null && to != null && !to.isAfter(from)) throw new DomainException(ErrorCode.VALIDATION);
            m.setWindow(from, to);
        }
        if (s.key() != null) {
            if (m.getType() != EnrolMethod.Type.SELF) throw new DomainException(ErrorCode.VALIDATION);
            m.setKeyHash(s.key().isEmpty() ? null : hasher.hash(s.key()));
        }
        if (s.maxEnrolled() != null) {
            if (s.maxEnrolled() < 0) throw new DomainException(ErrorCode.VALIDATION);
            m.setMaxEnrolled(s.maxEnrolled() == 0 ? null : s.maxEnrolled());
        }
        if (s.expiryAction() != null) m.setExpiryAction(s.expiryAction());
        if (s.removedAction() != null) m.setRemovedAction(s.removedAction());
        if (s.enabled() != null) m.setStatus(s.enabled() ? EnrolMethod.Status.ENABLED : EnrolMethod.Status.DISABLED);
    }

    /** Poner o quitar el paralelo de destino es escribir paralelos: además de {@code enrol:config}, {@code group:manage} sin restricción. */
    private void requireTargetWrite(UUID courseId, MethodSpec spec) {
        if (spec.groupId() != null || spec.clearGroup()) groups.requirePlacement(courseId);
    }

    /** El paralelo de destino solo vale en SELF y COHORT y ha de ser de este curso; {@code clearGroup} lo quita. */
    private void applyTarget(EnrolMethod m, MethodSpec s) {
        if (s.clearGroup()) {
            m.setGroupId(null);      // quitar gana si llegan las dos cosas
        } else if (s.groupId() != null) {
            if (m.getType() != EnrolMethod.Type.SELF && m.getType() != EnrolMethod.Type.COHORT) throw new DomainException(ErrorCode.VALIDATION);
            groups.requireTarget(m.getCourseId(), s.groupId());
            m.setGroupId(s.groupId());
        }
    }

    // ================================================================== matrícula manual

    /**
     * Function: enrol
     *
     * Matricula (o actualiza la matrícula de) cada usuario con el método manual del curso, todo o nada. Idempotente. Exige
     * {@code enrol:manage} sin restricción de paralelo y que el curso no sea de solo lectura.
     *
     * Parameters:
     *
     *    courseId  - Curso destino.
     *    userIds   - Personas a matricular.
     *    roleCode  - Rol de curso; nulo o en blanco usa el del método manual.
     *    startsAt  - Inicio de la ventana; nulo = sin inicio.
     *    endsAt    - Fin de la ventana; nulo = sin fin (o inicio más el periodo del método, si lo tiene).
     *    suspended - Crea o deja la matrícula suspendida.
     *
     * Returns:
     *
     *    Las matrículas resultantes, en el orden de {@code userIds}.
     */
    public List<Enrollment> enrol(UUID courseId, Collection<UUID> userIds, String roleCode, Instant startsAt, Instant endsAt, boolean suspended) {
        CourseView c = courses.require(courseId);
        requireEnrolWrite(c);
        c.requireWritable();
        List<Enrollment> out = new ArrayList<>();
        for (UUID userId : userIds) out.add(enrolInternal(c, userId, roleCode, startsAt, endsAt, suspended));
        return out;
    }

    /**
     * Function: enrolAll
     *
     * Matricula a varias personas y las pone en el paralelo, todo o nada: si a alguna la protege una pertenencia de método
     * ({@code GROUP_MEMBERSHIP_PROTECTED}, 409) no queda escrita ninguna matrícula. Exige además {@code group:manage} sin restricción.
     */
    public List<Enrollment> enrolAll(UUID courseId, Collection<UUID> userIds, String roleCode, Instant startsAt, Instant endsAt,
                                     boolean suspended, UUID groupId) {
        CourseView c = courses.require(courseId);
        requireEnrolWrite(c);
        requirePlacement(c);
        c.requireWritable();
        List<Enrollment> out = new ArrayList<>();
        for (UUID userId : userIds) {
            out.add(enrolInternal(c, userId, roleCode, startsAt, endsAt, suspended));
            placeOrFail(courseId, groupId, userId);
        }
        return out;
    }

    /**
     * Function: enrolIfAbsent
     *
     * Matrícula manual de una persona desde la carga masiva ({@code Roster.enrol}), con las puertas de {@link #enrolAll}: permiso primero
     * ({@code enrol:manage} sin restricción y, con paralelo, {@code group:manage}) y después el 409 de solo lectura.
     *
     * Si ya tiene la matrícula manual no se crea otra ni se cambia (rol, fechas y estado se quedan: volver a cargar el mismo archivo no
     * reactiva una suspensión); el paralelo se aplica igual, con las reglas de añadir a mano.
     */
    public void enrolIfAbsent(UUID courseId, UUID userId, String roleCode, UUID groupId) {
        CourseView c = courses.require(courseId);
        requireEnrolWrite(c);
        if (groupId != null) requirePlacement(c);
        c.requireWritable();
        if (roleCode != null && !roleCode.isBlank()) requireCourseRole(roleCode);
        EnrolMethod m = ensureManualMethod(courseId);
        if (enrollments.findByMethodIdAndUserId(m.getId(), userId).isEmpty()) enrolInternal(c, userId, roleCode, null, null, false);
        if (groupId != null) placeOrFail(courseId, groupId, userId);
    }

    /**
     * Function: placeOrFail
     *
     * Pone a la persona en el paralelo con la misma operación que añadir a mano; 409 si una pertenencia de método la retiene.
     */
    private void placeOrFail(UUID courseId, UUID groupId, UUID userId) {
        if (CourseGroupService.PROTECTED.equals(groups.place(courseId, groupId, List.of(userId)).get(0).outcome())) {
            throw new DomainException(ErrorCode.GROUP_MEMBERSHIP_PROTECTED);
        }
    }

    /**
     * Function: enrolInternal
     *
     * Núcleo de la matrícula manual, sin comprobar permisos: la crea o la actualiza (rol, ventana y estado), concede o retira el rol de
     * curso ({@link #syncRoles}) y reconcilia los paralelos de la persona.
     *
     * Si {@code endsAt} es nulo y el método manual define un periodo, el fin es el inicio (o ahora) más ese periodo.
     *
     * Throws:
     *
     *    DomainException con {@code VALIDATION} (rol inexistente o fin no posterior al inicio) o {@code NOT_FOUND} (usuario inexistente).
     */
    Enrollment enrolInternal(CourseView c, UUID userId, String roleCode, Instant startsAt, Instant endsAt, boolean suspended) {
        EnrolMethod m = ensureManualMethod(c.id());
        String role = roleCode == null || roleCode.isBlank() ? m.getRoleCode() : roleCode;
        requireCourseRole(role);
        if (accounts.findById(userId).isEmpty()) throw new DomainException(ErrorCode.NOT_FOUND);
        Instant end = endsAt;
        if (end == null && m.getPeriodSeconds() != null) end = (startsAt == null ? Instant.now() : startsAt).plusSeconds(m.getPeriodSeconds());
        validateWindow(startsAt, end);
        Optional<Enrollment> existing = enrollments.findByMethodIdAndUserId(m.getId(), userId);
        Enrollment e = existing.orElseGet(() -> new Enrollment(m.getId(), c.id(), userId, role, actorOrNull()));
        boolean roleChanged = existing.isPresent() && !e.getRoleCode().equals(role);
        e.setRoleCode(role);
        e.setWindow(startsAt, end);
        e.setStatus(suspended ? Enrollment.Status.SUSPENDED : Enrollment.Status.ACTIVE);
        enrollments.saveAndFlush(e);
        syncRoles(e, m, c.nodeId(), roleChanged);
        groups.reconcileTargets(c.id(), userId);
        return e;
    }

    public record ImportResult(int line, String login, String outcome, String message) { }

    /**
     * Function: importRows
     *
     * Importación masiva con el método manual: informa fila a fila; con {@code dryRun} solo valida (vista previa). Exige los mismos
     * permisos que matricular, también para la vista previa.
     *
     * Parameters:
     *
     *    courseId - Curso destino.
     *    rows     - Filas ya leídas del CSV ({@link EnrolmentCsv}).
     *    dryRun   - Si es cierto, no escribe nada.
     */
    public List<ImportResult> importRows(UUID courseId, List<EnrolmentCsv.Row> rows, boolean dryRun) {
        CourseView c = courses.require(courseId);
        requireEnrolWrite(c);      // también la vista previa
        boolean withGroups = rows.stream().anyMatch(r -> r.group() != null && !r.group().isBlank());
        if (withGroups) requirePlacement(c);      // antes de escribir nada: 403 para toda la petición
        c.requireWritable();
        CourseGroupService.Lookup lookup = withGroups ? groups.lookup(courseId) : null;      // una vez por importación
        EnrolMethod manual = dryRun ? methods.findByCourseIdAndType(courseId, EnrolMethod.Type.MANUAL).stream().findFirst().orElse(null)
                : ensureManualMethod(courseId);
        List<ImportResult> out = new ArrayList<>();
        for (EnrolmentCsv.Row r : rows) {
            if (r.parseError() != null) { out.add(new ImportResult(r.line(), r.login(), "ERROR", r.parseError())); continue; }
            Optional<UserAccount> user = accounts.findByLogin(r.login());
            if (user.isEmpty()) { out.add(new ImportResult(r.line(), r.login(), "ERROR", "user not found")); continue; }
            UUID groupId = null;
            if (r.group() != null && !r.group().isBlank()) {
                groupId = lookup.find(r.group()).orElse(null);
                if (groupId == null) { out.add(new ImportResult(r.line(), r.login(), "ERROR", GROUP_NOT_FOUND)); continue; }
            }
            try {
                String role = r.role() == null ? (manual == null ? DEFAULT_ROLE : manual.getRoleCode()) : r.role();
                requireCourseRole(role);
                validateWindow(r.start(), r.end());
                if (groupId != null && groups.wouldBeProtected(courseId, groupId, user.get().id(), manual == null ? null : manual.getId(), role)) {
                    out.add(new ImportResult(r.line(), r.login(), "ERROR", GROUP_PROTECTED));
                    continue;
                }
                boolean exists = manual != null && enrollments.findByMethodIdAndUserId(manual.getId(), user.get().id()).isPresent();
                if (!dryRun) {
                    enrolInternal(c, user.get().id(), r.role(), r.start(), r.end(), false);
                    if (groupId != null) placeOrFail(courseId, groupId, user.get().id());
                }
                out.add(new ImportResult(r.line(), r.login(), exists ? "UPDATED" : "CREATED", null));
            } catch (DomainException e) {
                out.add(new ImportResult(r.line(), r.login(), "ERROR", e.code().slug()));
            }
        }
        return out;
    }

    /**
     * Function: updateEnrollment
     *
     * Edita una matrícula (estado suspendido, rol o ventana) y reevalúa su rol de curso. Exige {@code enrol:manage} sin restricción de
     * paralelo y que el curso no sea de solo lectura.
     */
    public Enrollment updateEnrollment(UUID courseId, UUID enrollmentId, Boolean suspended, String roleCode, Instant startsAt,
                                       Instant endsAt, boolean clearStart, boolean clearEnd, UUID groupId, boolean clearGroup) {
        CourseView c = courses.require(courseId);
        requireEnrolWrite(c);
        if (groupId != null || clearGroup) requirePlacement(c);
        c.requireWritable();
        Enrollment e = enrollments.findByIdAndCourseId(enrollmentId, courseId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        EnrolMethod m = methods.findById(e.getMethodId()).orElseThrow();
        if (m.getType() == EnrolMethod.Type.MEMBERSHIP) throw new DomainException(ErrorCode.ENROLMENT_PROTECTED);
        boolean roleChanged = false;
        if (roleCode != null && !roleCode.equals(e.getRoleCode())) {
            if (m.getType() == EnrolMethod.Type.COHORT) throw new DomainException(ErrorCode.ENROLMENT_PROTECTED);
            requireCourseRole(roleCode);
            e.setRoleCode(roleCode);
            roleChanged = true;
        }
        Instant start = clearStart ? null : startsAt != null ? startsAt : e.getStartsAt();
        Instant end = clearEnd ? null : endsAt != null ? endsAt : e.getEndsAt();
        validateWindow(start, end);
        e.setWindow(start, end);
        if (suspended != null) e.setStatus(suspended ? Enrollment.Status.SUSPENDED : Enrollment.Status.ACTIVE);
        enrollments.saveAndFlush(e);
        syncRoles(e, m, c.nodeId(), roleChanged);
        if (roleChanged) groups.reconcileTargets(courseId, e.getUserId());      // docente ↔ estudiante cambia cuántos paralelos admite
        // la pertenencia es de la persona, no de la matrícula; quitar gana si llegan las dos cosas
        if (clearGroup) groups.clearMemberships(courseId, e.getUserId());
        else if (groupId != null) placeOrFail(courseId, groupId, e.getUserId());
        return e;
    }

    /**
     * Function: unenrol
     *
     * Da de baja una matrícula: la borra y revoca su rol de curso; el paralelo se reajusta (ver {@code CourseGroupService.onEnrollmentsRemoved}).
     */
    public void unenrol(UUID courseId, UUID enrollmentId) {
        CourseView c = courses.require(courseId);
        requireEnrolWrite(c);
        c.requireWritable();
        Enrollment e = enrollments.findByIdAndCourseId(enrollmentId, courseId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        EnrolMethod m = methods.findById(e.getMethodId()).orElseThrow();
        if (m.getType() == EnrolMethod.Type.COHORT || m.getType() == EnrolMethod.Type.MEMBERSHIP) throw new DomainException(ErrorCode.ENROLMENT_PROTECTED);
        remove(e, c.nodeId());
    }

    void remove(Enrollment e, long courseNodeId) {
        removeRow(e, courseNodeId);
        groups.onEnrollmentsRemoved(e.getCourseId(), List.of(e.getUserId()));
    }

    /**
     * Function: removeRow
     *
     * Borra la matrícula y revoca su rol; el paralelo lo reajusta quien llama (de golpe, si son varias).
     */
    private void removeRow(Enrollment e, long courseNodeId) {
        if (e.isEffective()) permissions.unassignRole(e.getUserId(), courseNodeId, SOURCE, e.getId().toString());
        enrollments.delete(e);
        enrollments.flush();
    }

    // ================================================================== autoservicio

    @Transactional(readOnly = true)
    public List<SelfOption> selfOptions(UUID courseId) {
        UUID me = userId();
        CourseView c = visibleCourse(courseId, me);
        Instant now = Instant.now();
        return methods.findByCourseIdAndType(courseId, EnrolMethod.Type.SELF).stream().filter(EnrolMethod::isEnabled).map(m -> {
            boolean enrolled = enrollments.findByMethodIdAndUserId(m.getId(), me).isPresent();
            boolean full = m.getMaxEnrolled() != null && enrollments.countByMethodId(m.getId()) >= m.getMaxEnrolled();
            return new SelfOption(m.getId(), m.getName(), m.getKeyHash() != null, withinWindow(m, now), full, enrolled,
                    m.getAvailableFrom(), m.getAvailableTo());
        }).toList();
    }

    /** Una clave ya comprobada fuera de la transacción: contra qué hash se comprobó y si coincidía. */
    public record KeyCheck(String keyHash, boolean matches) { }

    /** Lo que da un paso de {@link #selfEnrol}: la matrícula, o el método (con su hash) contra el que falta comprobar la clave. */
    public record SelfEnrolStep(Enrollment enrollment, UUID methodId, String keyHash) {
        static SelfEnrolStep done(Enrollment enrollment) { return new SelfEnrolStep(enrollment, null, null); }

        static SelfEnrolStep check(EnrolMethod method) { return new SelfEnrolStep(null, method.getId(), method.getKeyHash()); }

        public boolean done() { return enrollment != null; }
    }

    /**
     * Function: selfEnrol
     *
     * Un paso de la automatrícula; lo repite {@link SelfEnrolment}. Aquí no se calcula nada caro: comprobar la clave es un Argon2 y se
     * hace fuera de la transacción.
     *
     * Si hace falta saber si la clave vale para un método y {@code checked} no lo trae (o lo trae para otro hash: cambiaron la clave
     * entretanto), no se escribe nada y se devuelve qué comprobar; el intento cuenta para el freno de claves en ese momento, una vez por
     * cálculo. Con lo necesario ya comprobado, decide igual que si lo hubiera calculado aquí.
     *
     * Reglas: exige {@code enrol:self} y curso visible; es idempotente si ya está matriculado por un método de autoservicio disponible;
     * una suspensión en el curso (por cualquier método) no se sortea con una matrícula nueva; se prueban los métodos abiertos en el orden de
     * la interfaz y, como mucho, {@link #MAX_KEY_CHECKS_PER_REQUEST} claves por petición (el resto cuenta como incorrecta, sin KDF); una
     * docente restringida a su paralelo no entra por su cuenta en otro.
     *
     * Parameters:
     *
     *    courseId - Curso al que entrar.
     *    methodId - Método elegido; nulo prueba todos los de autoservicio habilitados.
     *    key      - Clave dada por la persona, o nula.
     *    checked  - Claves ya comprobadas por método.
     *
     * Returns:
     *
     *    La matrícula hecha, o el método contra el que falta comprobar la clave.
     *
     * Throws:
     *
     *    DomainException con {@code ENROLMENT_CLOSED}, {@code ENROLMENT_KEY_INVALID}, {@code ENROLMENT_FULL}, {@code RATE_LIMITED}
     *    (demasiados intentos de clave), {@code FORBIDDEN} o {@code COURSE_READ_ONLY}.
     */
    public SelfEnrolStep selfEnrol(UUID courseId, UUID methodId, String key, Map<UUID, KeyCheck> checked) {
        UUID me = userId();
        CourseView c = visibleCourse(courseId, me);
        if (!permissions.has(me, Capabilities.ENROL_SELF, c.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        c.requireWritable();
        Instant now = Instant.now();
        // Orden de la interfaz (sort_order, created_at): determinista, para que el tope de verificaciones de clave también lo sea.
        List<EnrolMethod> candidates = methods.findByCourseIdOrderBySortOrderAscCreatedAtAsc(courseId).stream()
                .filter(m -> m.getType() == EnrolMethod.Type.SELF)
                .filter(EnrolMethod::isEnabled).filter(m -> methodId == null || m.getId().equals(methodId)).toList();
        if (candidates.isEmpty()) throw new DomainException(ErrorCode.ENROLMENT_CLOSED);
        // Si ya está matriculado por algún método de autoservicio disponible, la operación es idempotente.
        for (EnrolMethod m : candidates) {
            Optional<Enrollment> existing = enrollments.findByMethodIdAndUserId(m.getId(), me);
            if (existing.isPresent()) {
                if (existing.get().getStatus() == Enrollment.Status.SUSPENDED) throw new DomainException(ErrorCode.ENROLMENT_CLOSED);
                return SelfEnrolStep.done(existing.get());
            }
        }
        // Una suspensión en el curso, por cualquier método, no se sortea con una matrícula nueva.
        if (enrollments.findByCourseIdAndUserId(courseId, me).stream().anyMatch(e -> e.getStatus() == Enrollment.Status.SUSPENDED)) {
            throw new DomainException(ErrorCode.ENROLMENT_CLOSED);
        }
        List<EnrolMethod> open = candidates.stream().filter(m -> withinWindow(m, now)).toList();
        if (open.isEmpty()) throw new DomainException(ErrorCode.ENROLMENT_CLOSED);
        EnrolMethod chosen = null;
        boolean keyRejected = false;
        int keyChecks = 0;
        for (EnrolMethod m : open) {
            if (m.getMaxEnrolled() != null && enrollments.countByMethodId(m.getId()) >= m.getMaxEnrolled()) continue;
            if (m.getKeyHash() == null) { chosen = m; break; }
            if (key != null && !key.isEmpty()) {
                // Los métodos con clave por curso no tienen límite: pasado el tope, el resto cuenta como clave incorrecta, sin KDF.
                if (keyChecks >= MAX_KEY_CHECKS_PER_REQUEST) { keyRejected = true; continue; }
                keyChecks++;
                KeyCheck check = checked.get(m.getId());
                if (check == null || !check.keyHash().equals(m.getKeyHash())) {
                    throttleKey(me, m.getId());
                    return SelfEnrolStep.check(m);
                }
                if (check.matches()) { chosen = m; break; }
                keyRejected = true;
            }
        }
        if (chosen == null) {
            if (keyRejected || open.stream().anyMatch(m -> m.getKeyHash() != null && (m.getMaxEnrolled() == null
                    || enrollments.countByMethodId(m.getId()) < m.getMaxEnrolled()))) {
                throw new DomainException(ErrorCode.ENROLMENT_KEY_INVALID);
            }
            throw new DomainException(ErrorCode.ENROLMENT_FULL);
        }
        // Una docente restringida a su paralelo no entra por su cuenta en otro: el destino del método la haría miembro de él
        // (conserva sus paralelos manuales) y pasaría a ver y calificar a sus estudiantes.
        if (chosen.getGroupId() != null && courseGroups.isRestricted(me, c)) throw new DomainException(ErrorCode.FORBIDDEN);
        Enrollment e = new Enrollment(chosen.getId(), courseId, me, chosen.getRoleCode(), me);
        Instant end = chosen.getPeriodSeconds() == null ? null : now.plusSeconds(chosen.getPeriodSeconds());
        e.setWindow(null, end);
        enrollments.saveAndFlush(e);
        syncRoles(e, chosen, c.nodeId(), false);
        groups.reconcileTargets(courseId, me);
        return SelfEnrolStep.done(e);
    }

    /**
     * Function: selfUnenrol
     *
     * Darse de baja de un curso al que se entró por autoservicio (aprox. {@code enrol/self:unenrolself}). Una matrícula suspendida (o
     * vencida que suspende en vez de desmatricular) no se borra dándose de baja, porque {@link #selfEnrol} crearía otra activa.
     *
     * Throws:
     *
     *    DomainException con {@code FORBIDDEN} si solo había matrículas que no se pueden borrar así, o {@code NOT_FOUND} si no tenía ninguna.
     */
    public void selfUnenrol(UUID courseId) {
        UUID me = userId();
        CourseView c = courses.require(courseId);
        c.requireWritable();   // sin capacidad previa que comprobar: darse de baja es de quien está matriculado
        Instant now = Instant.now();
        int removed = 0;
        boolean refused = false;
        for (Enrollment e : enrollments.findByCourseIdAndUserId(courseId, me)) {
            EnrolMethod m = methods.findById(e.getMethodId()).orElseThrow();
            if (m.getType() != EnrolMethod.Type.SELF) continue;
            // Una suspensión (o un vencimiento que suspende) no se borra dándose de baja: selfEnrol crearía otra matrícula activa.
            boolean expired = e.getEndsAt() != null && !e.getEndsAt().isAfter(now);
            if (e.getStatus() != Enrollment.Status.ACTIVE || (expired && m.getExpiryAction() != EnrolMethod.Action.UNENROL)) {
                refused = true;
                continue;
            }
            remove(e, c.nodeId());
            removed++;
        }
        if (removed == 0) throw new DomainException(refused ? ErrorCode.FORBIDDEN : ErrorCode.NOT_FOUND);
    }

    /**
     * Function: throttleKey
     *
     * Freno de claves de autoservicio: cuenta los intentos por usuario y método en una ventana de 10 minutos y, pasados
     * {@code MAX_KEY_ATTEMPTS}, responde {@code RATE_LIMITED}.
     */
    private void throttleKey(UUID userId, UUID methodId) {
        AtomicInteger n = keyFailures.get(userId + "|" + methodId, k -> new AtomicInteger());
        if (n.incrementAndGet() > MAX_KEY_ATTEMPTS) throw new DomainException(ErrorCode.RATE_LIMITED);
    }

    // ================================================================== consultas

    /**
     * Function: participants
     *
     * Participantes del curso, una fila por matrícula. Exige {@code enrol:view}.
     *
     * Parameters:
     *
     *    courseId - Curso.
     *    role     - Filtro por rol de curso.
     *    status   - Filtro por estado de la matrícula.
     *    query    - Búsqueda de texto sobre la persona.
     *    group    - null = todos, {@link CourseGroups#NO_GROUP} = sin paralelo, otro valor = ese paralelo (vacío si quien mira no lo ve).
     *
     * Un docente restringido no ve las filas de estudiantes de otros paralelos; las de docentes no se filtran.
     */
    @Transactional(readOnly = true)
    public List<Participant> participants(UUID courseId, String role, Enrollment.Status status, String query, UUID group) {
        CourseView c = courses.require(courseId);
        require(Capabilities.ENROL_VIEW, c);
        UUID me = userId();
        boolean restricted = courseGroups.isRestricted(me, c);        // se resuelve una sola vez por petición
        if (group != null && !CourseGroups.NO_GROUP.equals(group) && !courseGroups.seesGroup(me, c, group, restricted)) return List.of();
        List<Enrollment> all = enrollments.findByCourseId(courseId).stream()
                .filter(e -> role == null || role.isBlank() || e.getRoleCode().equals(role))
                .filter(e -> status == null || e.getStatus() == status).toList();
        Map<UUID, UserAccount> users = accounts.findAllById(all.stream().map(Enrollment::getUserId).distinct().toList()).stream()
                .collect(Collectors.toMap(UserAccount::id, Function.identity()));
        Map<UUID, EnrolMethod> byMethod = methods.findByCourseIdOrderBySortOrderAscCreatedAtAsc(courseId).stream()
                .collect(Collectors.toMap(EnrolMethod::getId, Function.identity()));
        Map<UUID, List<GroupRef>> groupsOf = courseGroups.groupsByUser(courseId, users.keySet());
        Predicate<Enrollment> inGroup = e -> true;
        if (CourseGroups.NO_GROUP.equals(group)) {
            inGroup = e -> groupsOf.getOrDefault(e.getUserId(), List.of()).isEmpty();
        } else if (group != null) {
            inGroup = e -> groupsOf.getOrDefault(e.getUserId(), List.of()).stream().anyMatch(g -> g.id().equals(group));
        }
        Predicate<Enrollment> visible = e -> true;
        if (restricted) {
            Set<String> studentRoles = permissions.courseRoles().stream().filter(r -> "STUDENT".equals(r.archetype()))
                    .map(RoleView::code).collect(Collectors.toSet());
            Set<UUID> seen = courseGroups.visibleAmong(me, c, true, all.stream().filter(e -> studentRoles.contains(e.getRoleCode()))
                    .map(Enrollment::getUserId).distinct().toList());
            visible = e -> !studentRoles.contains(e.getRoleCode()) || seen.contains(e.getUserId());
        }
        // un restringido no recibe el id ni el nombre de los paralelos que no ve
        Set<UUID> mine = restricted ? courseGroups.groupsOf(me, courseId).stream().map(GroupRef::id).collect(Collectors.toSet()) : Set.of();
        Function<UUID, List<GroupRef>> shown = userId -> {
            List<GroupRef> all2 = groupsOf.getOrDefault(userId, List.of());
            return restricted ? all2.stream().filter(g -> mine.contains(g.id())).toList() : all2;
        };
        String q = query == null ? "" : query.trim().toLowerCase();
        return all.stream().filter(e -> users.containsKey(e.getUserId())).filter(inGroup).filter(visible)
                .map(e -> new Participant(e, users.get(e.getUserId()), byMethod.get(e.getMethodId()), shown.apply(e.getUserId())))
                .filter(p -> q.isEmpty() || p.user().displayName().toLowerCase().contains(q) || p.user().username().toLowerCase().contains(q)
                        || p.user().email().toLowerCase().contains(q))
                .sorted(Comparator.comparing((Participant p) -> p.user().displayName().toLowerCase()).thenComparing(p -> p.enrollment().getId()))
                .toList();
    }

    /** Usuarios que el docente puede matricular: búsqueda acotada, marcando los ya matriculados. Con la misma guarda que matricular. */
    @Transactional(readOnly = true)
    public Map<UserAccount, Boolean> enrollableUsers(UUID courseId, String query) {
        CourseView c = courses.require(courseId);
        requireEnrolWrite(c);
        Set<UUID> enrolled = enrollments.findByCourseId(courseId).stream().map(Enrollment::getUserId).collect(Collectors.toSet());
        Map<UserAccount, Boolean> out = new LinkedHashMap<>();
        accounts.search(query, org.springframework.data.domain.PageRequest.of(0, 20, org.springframework.data.domain.Sort.by("displayName")))
                .forEach(u -> out.put(u, enrolled.contains(u.id())));
        return out;
    }

    /**
     * Function: myCourses
     *
     * Cursos de la persona autenticada con matrícula vigente, sin los que le quedan ocultos, con sus roles y cuándo termina su acceso
     * (nulo si alguna de sus matrículas no vence), ordenados por nombre.
     */
    @Transactional(readOnly = true)
    public List<MyCourse> myCourses() {
        UUID me = userId();
        Map<UUID, List<Enrollment>> byCourse = enrollments.findByUserIdAndEffectiveTrue(me).stream()
                .collect(Collectors.groupingBy(Enrollment::getCourseId));
        // Los ocultos se calculan de una vez: `isHiddenFor` por curso releía todas las categorías en cada vuelta.
        Set<UUID> hidden = courses.hiddenForAmong(byCourse.keySet(), me);
        List<MyCourse> out = new ArrayList<>();
        for (CourseView c : courses.findAll(byCourse.keySet())) {
            if (hidden.contains(c.id())) continue;
            List<Enrollment> list = byCourse.get(c.id());
            Instant ends = list.stream().map(Enrollment::getEndsAt).filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(null);
            if (list.stream().anyMatch(e -> e.getEndsAt() == null)) ends = null;       // alguna matrícula sin fin: acceso indefinido
            out.add(new MyCourse(c, list.stream().map(Enrollment::getRoleCode).distinct().sorted().toList(), ends));
        }
        out.sort(Comparator.comparing(m -> m.course().fullName().toLowerCase()));
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isEnrolled(UUID userId, UUID courseId) {
        return enrollments.existsByCourseIdAndUserIdAndEffectiveTrue(courseId, userId);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isEnrolledStudent(UUID userId, UUID courseId) {
        List<String> studentRoles = studentRoleCodes();
        return !studentRoles.isEmpty() && enrollments.existsByCourseIdAndUserIdAndEffectiveTrueAndRoleCodeIn(courseId, userId, studentRoles);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> courseIdsOf(UUID userId) {
        return enrollments.findByUserIdAndEffectiveTrue(userId).stream().map(Enrollment::getCourseId).distinct().toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> enrolledUserIds(UUID courseId) {
        return enrollments.findEffectiveUserIdsByCourseId(courseId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> enrolledStudentIds(UUID courseId) {
        List<String> studentRoles = studentRoleCodes();
        return studentRoles.isEmpty() ? List.of() : enrollments.findEffectiveUserIdsByCourseIdAndRoleCodeIn(courseId, studentRoles);
    }

    /**
     * Function: studentIdsAnyState
     *
     * Estudiantes con cualquier matrícula en el curso. Sin mirar si la matrícula está vigente, suspendida o vencida: solo deja fuera a
     * quien ya no tiene ninguna (se borró).
     */
    @Override
    @Transactional(readOnly = true)
    public List<UUID> studentIdsAnyState(UUID courseId) {
        List<String> studentRoles = studentRoleCodes();
        return studentRoles.isEmpty() ? List.of() : enrollments.findUserIdsByCourseIdAndRoleCodeIn(courseId, studentRoles);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> studentCourseIdsAnyState(UUID userId) {
        List<String> studentRoles = studentRoleCodes();
        return studentRoles.isEmpty() ? List.of() : enrollments.findCourseIdsByUserIdAndRoleCodeIn(userId, studentRoles);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isStudentAnyState(UUID userId, UUID courseId) {
        List<String> studentRoles = studentRoleCodes();
        return !studentRoles.isEmpty() && enrollments.existsByCourseIdAndUserIdAndRoleCodeIn(courseId, userId, studentRoles);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, String> studentEnrolmentStates(UUID courseId, Instant now) {
        List<String> studentRoles = studentRoleCodes();
        if (studentRoles.isEmpty()) return Map.of();
        Map<UUID, EnrolMethod> byId = methods.findByCourseIdOrderBySortOrderAscCreatedAtAsc(courseId).stream()
                .collect(Collectors.toMap(EnrolMethod::getId, Function.identity()));
        Map<UUID, String> out = new HashMap<>();
        for (Enrollment e : enrollments.findByCourseIdAndRoleCodeIn(courseId, studentRoles)) {
            EnrolMethod m = byId.get(e.getMethodId());
            String state = m != null && isEffective(e, m, now) ? ENROLMENT_ACTIVE
                    : e.getStatus() == Enrollment.Status.SUSPENDED ? ENROLMENT_SUSPENDED : ENROLMENT_EXPIRED;
            out.merge(e.getUserId(), state, (a, b) -> ENROLMENT_STATES.indexOf(a) <= ENROLMENT_STATES.indexOf(b) ? a : b);
        }
        return out;
    }

    private static final String ENROLMENT_ACTIVE = "ACTIVE", ENROLMENT_SUSPENDED = "SUSPENDED", ENROLMENT_EXPIRED = "EXPIRED";
    /** De más a menos fuerte: con varias matrículas manda la primera que tenga. */
    private static final List<String> ENROLMENT_STATES = List.of(ENROLMENT_ACTIVE, ENROLMENT_SUSPENDED, ENROLMENT_EXPIRED);

    /**
     * Function: studentRoleCodes
     *
     * Códigos de los roles de curso de arquetipo estudiante. Si no hay ninguno, las consultas de estudiantes responden vacío.
     */
    private List<String> studentRoleCodes() {
        return permissions.courseRoles().stream().filter(r -> "STUDENT".equals(r.archetype())).map(RoleView::code).toList();
    }

    // ================================================================== cohortes (sincronización)
    // La cohorte sigue funcionando con su curso cerrado (su periodo es informativo): lo que se salta es escribir en ESE curso, que queda
    // como foto fija; el primer repaso tras reabrir el periodo (syncAllCohortMethods) aplica lo pendiente.

    /** Matricula a los miembros que faltan y retira a quienes dejaron la cohorte; no reactiva matrículas suspendidas. No toca un curso de solo lectura. */
    void syncCohortMethod(EnrolMethod m) {
        CourseView c = courses.require(m.getCourseId());
        if (c.readOnly()) return;
        Set<UUID> memberIds = new HashSet<>(members.userIds(m.getCohortId()));
        Map<UUID, Enrollment> existing = enrollments.findByMethodId(m.getId()).stream()
                .collect(Collectors.toMap(Enrollment::getUserId, Function.identity()));
        List<UUID> created = new ArrayList<>();
        List<UUID> removed = new ArrayList<>();
        for (UUID uid : memberIds) {
            if (!existing.containsKey(uid)) {
                createSyncedEnrollment(m, c, uid);
                created.add(uid);
            }
        }
        for (Enrollment e : existing.values()) {
            if (!memberIds.contains(e.getUserId()) && applyRemoval(m, c, e)) removed.add(e.getUserId());
        }
        groups.onEnrollmentsRemoved(c.id(), removed);
        groups.reconcileTargets(c.id(), created);
    }

    void onMemberAdded(UUID cohortId, UUID userId) {
        for (EnrolMethod m : methods.findByCohortId(cohortId)) {
            CourseView c = courses.require(m.getCourseId());
            if (c.readOnly()) continue;
            Optional<Enrollment> existing = enrollments.findByMethodIdAndUserId(m.getId(), userId);
            if (existing.isEmpty()) {
                createSyncedEnrollment(m, c, userId);
            } else if (existing.get().getStatus() == Enrollment.Status.SUSPENDED) {
                existing.get().setStatus(Enrollment.Status.ACTIVE);
                enrollments.saveAndFlush(existing.get());
                syncRoles(existing.get(), m, c.nodeId(), false);
            }
            groups.reconcileTargets(c.id(), userId);
        }
    }

    void onMemberRemoved(UUID cohortId, UUID userId) {
        for (EnrolMethod m : methods.findByCohortId(cohortId)) {
            enrollments.findByMethodIdAndUserId(m.getId(), userId).ifPresent(e -> {
                CourseView c = courses.require(m.getCourseId());
                if (c.readOnly()) return;
                if (applyRemoval(m, c, e)) groups.onEnrollmentsRemoved(c.id(), List.of(userId));
            });
        }
    }

    private void createSyncedEnrollment(EnrolMethod m, CourseView c, UUID userId) {
        Enrollment e = new Enrollment(m.getId(), c.id(), userId, m.getRoleCode(), actorOrNull());
        if (m.getPeriodSeconds() != null) e.setWindow(null, Instant.now().plusSeconds(m.getPeriodSeconds()));
        enrollments.saveAndFlush(e);
        syncRoles(e, m, c.nodeId(), false);
    }

    /** Suspende o borra la matrícula según el método; devuelve si se borró (entonces el paralelo lo reajusta quien llama). */
    private boolean applyRemoval(EnrolMethod m, CourseView c, Enrollment e) {
        if (m.getRemovedAction() == EnrolMethod.Action.UNENROL) {
            removeRow(e, c.nodeId());
            return true;
        }
        if (e.getStatus() != Enrollment.Status.SUSPENDED) {
            e.setStatus(Enrollment.Status.SUSPENDED);
            enrollments.saveAndFlush(e);
            syncRoles(e, m, c.nodeId(), false);
        }
        return false;
    }

    // ================================================================== reconciliación (tarea periódica por institución)

    /**
     * Function: reconcile
     *
     * Tarea periódica por institución: concede o retira los roles cuando una ventana de fechas empieza o vence, y desmatricula las
     * vencidas con acción de caducidad {@code UNENROL}. Procesa en rondas de 200 (hasta 10 por fase). Las consultas excluyen los cursos de
     * solo lectura (en SQL, ver {@code EnrollmentRepository}): sus matrículas esperan a que se reabra el periodo.
     *
     * Returns:
     *
     *    Cuántas matrículas cambió.
     */
    public int reconcile() {
        int changed = 0;
        Map<UUID, CourseView> courseCache = new HashMap<>();
        for (int round = 0; round < 10; round++) {
            List<UUID> ids = enrollments.findOutOfSync(200);
            if (ids.isEmpty()) break;
            for (UUID id : ids) {
                Enrollment e = enrollments.findById(id).orElse(null);
                if (e == null) continue;
                EnrolMethod m = methods.findById(e.getMethodId()).orElseThrow();
                CourseView c = courseCache.computeIfAbsent(e.getCourseId(), courses::require);
                syncRoles(e, m, c.nodeId(), false);
                changed++;
            }
            enrollments.flush();
        }
        for (int round = 0; round < 10; round++) {
            List<UUID> ids = enrollments.findExpiredToUnenrol(200);
            if (ids.isEmpty()) break;
            for (UUID id : ids) {
                Enrollment e = enrollments.findById(id).orElse(null);
                if (e == null) continue;
                CourseView c = courseCache.computeIfAbsent(e.getCourseId(), courses::require);
                remove(e, c.nodeId());
                changed++;
            }
        }
        if (changed > 0) log.info("Matrículas reconciliadas: {}", changed);
        return changed;
    }

    /**
     * Function: syncAllCohortMethods
     *
     * Red de seguridad frente a eventos perdidos: repasa todos los métodos de cohorte de la institución y repara los paralelos de
     * destino de los cursos que tengan algún método con destino (con una sola lectura de métodos; si ninguno lo tiene, no se toca ningún
     * curso). Los cursos de solo lectura se saltan (lo hacen {@link #syncCohortMethod} y {@code CourseGroupService.reconcileTargets});
     * al reabrir su periodo, la siguiente pasada los pone al día.
     */
    public void syncAllCohortMethods() {
        List<EnrolMethod> all = methods.findAll();
        for (EnrolMethod m : all) {
            if (m.getType() == EnrolMethod.Type.COHORT) syncCohortMethod(m);
        }
        all.stream().filter(m -> m.getGroupId() != null).map(EnrolMethod::getCourseId).distinct().forEach(groups::reconcileTargets);
    }

    // ================================================================== helpers

    /**
     * Function: syncRoles
     *
     * Hace que la concesión del rol de curso coincida con la vigencia de la matrícula: si dejó de ser vigente (o cambió el rol) revoca la
     * asignación; si debe serlo y no lo es, la concede. Mantiene el indicador {@code effective} de la matrícula.
     *
     * Parameters:
     *
     *    e            - Matrícula a sincronizar.
     *    m            - Su método.
     *    courseNodeId - Nodo del curso en el árbol de contextos, donde se asignan los roles.
     *    roleChanged  - Si el rol de la matrícula acaba de cambiar (fuerza revocar el anterior).
     */
    void syncRoles(Enrollment e, EnrolMethod m, long courseNodeId, boolean roleChanged) {
        boolean should = isEffective(e, m, Instant.now());
        if (e.isEffective() && (!should || roleChanged)) {
            permissions.unassignRole(e.getUserId(), courseNodeId, SOURCE, e.getId().toString());
            e.setEffective(false);
        }
        if (should && !e.isEffective()) {
            permissions.assignRole(e.getUserId(), e.getRoleCode(), courseNodeId, SOURCE, e.getId().toString());
            e.setEffective(true);
        }
        enrollments.save(e);
    }

    /**
     * Function: isEffective
     *
     * Regla de vigencia: la matrícula está activa (no suspendida), su método habilitado y {@code now} cae dentro de su ventana
     * ({@code startsAt} incluido, {@code endsAt} excluido).
     */
    static boolean isEffective(Enrollment e, EnrolMethod m, Instant now) {
        return e.getStatus() == Enrollment.Status.ACTIVE && m.isEnabled()
                && (e.getStartsAt() == null || !e.getStartsAt().isAfter(now))
                && (e.getEndsAt() == null || e.getEndsAt().isAfter(now));
    }

    private static boolean withinWindow(EnrolMethod m, Instant now) {
        return (m.getAvailableFrom() == null || !m.getAvailableFrom().isAfter(now)) && (m.getAvailableTo() == null || m.getAvailableTo().isAfter(now));
    }

    private static void validateWindow(Instant start, Instant end) {
        if (start != null && end != null && !end.isAfter(start)) throw new DomainException(ErrorCode.VALIDATION);
    }

    private void requireCourseRole(String code) {
        if (permissions.courseRoles().stream().map(RoleView::code).noneMatch(code::equals)) throw new DomainException(ErrorCode.VALIDATION);
    }

    private CourseView visibleCourse(UUID courseId, UUID userId) {
        CourseView c = courses.require(courseId);
        if (courses.isHiddenFor(courseId, userId)) throw new DomainException(ErrorCode.NOT_FOUND);
        return c;
    }

    private void require(String capability, CourseView c) {
        if (!permissions.has(userId(), capability, c.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
    }

    /**
     * Matricular, editar una matrícula, dar de baja, importar (también la vista previa) y buscar a quién matricular: {@code enrol:manage}
     * y no estar restringido a los propios paralelos. Quien lo está alcanzaría con estas escrituras a estudiantes de otros paralelos, o
     * se levantaría la restricción matriculando como docente a una segunda cuenta (la misma razón que en {@code CourseGroupService.requireManage}).
     * La autoinscripción y los caminos del sistema (cohortes, membresías, reconciliación) no pasan por aquí.
     */
    private void requireEnrolWrite(CourseView c) {
        require(Capabilities.ENROL_MANAGE, c);
        if (courseGroups.isRestricted(userId(), c)) throw new DomainException(ErrorCode.FORBIDDEN);
    }

    /**
     * Escribir paralelos al matricular, tras {@link #requireEnrolWrite} (que ya descartó la restricción, resuelta una vez por petición):
     * falta solo {@code group:manage}. Es la guarda de {@code CourseGroupService.requirePlacement} sin volver a resolver la restricción.
     */
    private void requirePlacement(CourseView c) {
        require(Capabilities.GROUP_MANAGE, c);
    }

    private static UUID userId() { return AuthenticatedPrincipal.current().userId(); }

    private static UUID actorOrNull() {
        return AuthenticatedPrincipal.find().filter(p -> p.kind() == AuthenticatedPrincipal.Kind.USER).map(AuthenticatedPrincipal::userId).orElse(null);
    }
}
