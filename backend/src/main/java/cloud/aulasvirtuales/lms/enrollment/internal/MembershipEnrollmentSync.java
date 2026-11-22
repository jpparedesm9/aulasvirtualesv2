package cloud.aulasvirtuales.lms.enrollment.internal;

import cloud.aulasvirtuales.lms.catalog.CourseCreated;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.CourseVisibilityChanged;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.EnrolMethod;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.Enrollment;
import cloud.aulasvirtuales.lms.enrollment.internal.repo.EnrolMethodRepository;
import cloud.aulasvirtuales.lms.enrollment.internal.repo.EnrollmentRepository;
import cloud.aulasvirtuales.lms.membership.MembershipChanged;
import cloud.aulasvirtuales.lms.membership.Memberships;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: MembershipEnrollmentSync
 *
 * Matrícula por membresía (spec B §4.4, patrón de cohorte): un método MEMBERSHIP por curso; todo miembro vigente queda matriculado como
 * estudiante en cada curso visible y, al dejar de serlo, sus matrículas MEMBERSHIP se SUSPENDEN (el progreso se conserva). No toca
 * matrículas MANUAL/SELF/COHORT.
 *
 * Los oyentes corren tras el commit que los provoca; el trabajo se parte en lotes (por curso o por grupo de miembros), cada uno en una
 * transacción NUEVA bajo la institución y breve, para no retener bloqueos sobre toda la institución. Un lote que falla se registra y lo
 * repara {@link #repair} en el repaso periódico; nada se propaga al llamador. Un curso de solo lectura (periodo cerrado) no se toca,
 * ni para matricular ni para suspender: el primer repaso tras reabrir su periodo aplica lo pendiente.
 */
@Component
public class MembershipEnrollmentSync {

    private static final Logger log = LoggerFactory.getLogger(MembershipEnrollmentSync.class);
    static final String METHOD_NAME = "Membresía";
    static final int COURSE_CHUNK = 25;
    static final int MEMBER_CHUNK = 100;

    private final EnrolMethodRepository methods;
    private final EnrollmentRepository enrollments;
    private final EnrollmentService enrollment;
    private final Courses courses;
    private final Memberships memberships;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate newTx;

    MembershipEnrollmentSync(EnrolMethodRepository methods, EnrollmentRepository enrollments, EnrollmentService enrollment, Courses courses,
                             Memberships memberships, JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        this.methods = methods;
        this.enrollments = enrollments;
        this.enrollment = enrollment;
        this.courses = courses;
        this.memberships = memberships;
        this.jdbc = jdbc;
        this.newTx = new TransactionTemplate(txManager);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * Function: onMembershipChanged
     *
     * Lo publica membresías ya tras su commit y sin institución en el contexto: se fija la del evento.
     */
    @EventListener
    public void onMembershipChanged(MembershipChanged e) {
        guarded(e.tenantId(), () -> syncMember(e.tenantId(), e.userId()));
    }

    @EventListener
    public void onCourseCreated(CourseCreated e) { afterCommit(e.courseId()); }

    @EventListener
    public void onCourseVisibilityChanged(CourseVisibilityChanged e) {
        if (e.visible()) afterCommit(e.courseId());   // un curso que se oculta conserva sus matrículas (R7)
    }

    /**
     * Function: repair
     *
     * Red de seguridad (eventos perdidos, cambios de visibilidad de categorías): lo llama {@link EnrollmentJobs} SIN transacción abierta,
     * bajo la institución; cada curso o grupo de miembros va en su lote.
     *
     * Returns:
     *
     *    Cuántas matrículas cambió.
     */
    public int repair(UUID tenantId) {
        try {
            return repair(tenantId, new HashSet<>(memberships.activeMemberIds(tenantId)));
        } catch (RuntimeException e) {
            log.warn("Reparación de matrículas por membresía interrumpida en la institución {} ({})", tenantId, describe(e));
            return 0;
        }
    }

    /**
     * Function: repair
     *
     * Reparación con una foto de miembros vigentes ya tomada. La foto solo decide qué miembros se recorren: cada lote relee la vigencia de
     * cada usuario DENTRO de su transacción, tras tomar el bloqueo, así que una foto vieja nunca matricula a quien ya venció ni suspende a
     * quien ya volvió a ser miembro. Público para que las pruebas fijen la carrera sin hilos.
     */
    public int repair(UUID tenantId, Set<UUID> active) {
        int changed = 0;
        try {
            List<UUID> sorted = active.stream().sorted().toList();
            if (!sorted.isEmpty()) {
                for (CourseView c : visibleSorted()) {
                    for (List<UUID> chunk : chunks(sorted, MEMBER_CHUNK)) {
                        changed += batch(tenantId, () -> enrollChunk(tenantId, method(c), c, chunk));
                    }
                }
            }
            for (EnrolMethod m : writableMethods()) {
                changed += batch(tenantId, () -> suspendFormerMembers(tenantId, m, active));
            }
        } catch (RuntimeException e) {
            log.warn("Reparación de matrículas por membresía interrumpida en la institución {} ({})", tenantId, describe(e));
        }
        if (changed > 0) log.info("Matrículas por membresía reparadas: {}", changed);
        return changed;
    }

    /**
     * Function: syncMember
     *
     * Alinea las matrículas de un usuario con su estado de miembro (bajo la institución del contexto). La lectura de aquí solo elige qué
     * pasada recorrer; cada lote relee la vigencia dentro de su transacción y bajo el bloqueo (ver {@link #enrolPass}).
     */
    void syncMember(UUID tenantId, UUID userId) {
        if (memberships.isActiveMember(tenantId, userId)) enrolPass(tenantId, userId); else suspendPass(tenantId, userId);
    }

    /**
     * Function: enrolPass
     *
     * Matricula o reactiva al usuario en los cursos visibles; cada lote lo hace solo si SIGUE siendo miembro vigente en ese momento.
     */
    public int enrolPass(UUID tenantId, UUID userId) {
        int changed = 0;
        for (List<CourseView> chunk : chunks(visibleSorted(), COURSE_CHUNK)) {
            changed += batch(tenantId, () -> {
                if (!memberships.isActiveMember(tenantId, userId)) return 0;   // venció tras la decisión: no se reactiva nada
                int n = 0;
                for (CourseView c : chunk) {
                    EnrolMethod m = method(c);
                    if (ensureEnrolled(m, c, userId, enrollments.findByMethodIdAndUserId(m.getId(), userId).orElse(null))) n++;
                }
                return n;
            });
        }
        return changed;
    }

    /**
     * Function: suspendPass
     *
     * Suspende las matrículas MEMBERSHIP del usuario; cada lote lo hace solo si NO es miembro vigente en ese momento.
     */
    public int suspendPass(UUID tenantId, UUID userId) {
        int changed = 0;
        for (EnrolMethod m : writableMethods()) {
            changed += batch(tenantId, () -> {
                if (memberships.isActiveMember(tenantId, userId)) return 0;   // volvió a ser miembro tras la decisión: no se suspende
                return enrollments.findByMethodIdAndUserId(m.getId(), userId).map(en -> suspend(m, en) ? 1 : 0).orElse(0);
            });
        }
        return changed;
    }

    /** Matricula a los miembros vigentes en un curso (nuevo o que pasa a ser visible); no hace nada si el curso no es visible. */
    void syncCourse(UUID tenantId, UUID courseId) {
        Optional<CourseView> course = visibleSorted().stream().filter(c -> c.id().equals(courseId)).findFirst();
        if (course.isEmpty()) return;
        List<UUID> members = memberships.activeMemberIds(tenantId).stream().sorted().toList();
        for (List<UUID> chunk : chunks(members, MEMBER_CHUNK)) {
            batch(tenantId, () -> enrollChunk(tenantId, method(course.get()), course.get(), chunk));
        }
    }

    // ------------------------------------------------------------------ lotes

    /** Solo matricula a quien es miembro vigente AHORA (lectura fresca dentro del lote, tras el bloqueo), no a quien lo era en la foto. */
    private int enrollChunk(UUID tenantId, EnrolMethod m, CourseView c, List<UUID> userIds) {
        List<UUID> current = userIds.stream().filter(u -> memberships.isActiveMember(tenantId, u)).toList();
        if (current.isEmpty()) return 0;
        Map<UUID, Enrollment> existing = enrollments.findByMethodIdAndUserIdIn(m.getId(), current).stream()
                .collect(Collectors.toMap(Enrollment::getUserId, e -> e));
        int n = 0;
        for (UUID userId : current) if (ensureEnrolled(m, c, userId, existing.get(userId))) n++;
        return n;
    }

    /** Suspende las matrículas del método de quien ya no es miembro; relee la vigencia de los que no estaban en la foto del repaso. */
    private int suspendFormerMembers(UUID tenantId, EnrolMethod m, Set<UUID> active) {
        int n = 0;
        for (Enrollment en : enrollments.findByMethodId(m.getId()).stream().sorted(Comparator.comparing(Enrollment::getId)).toList()) {
            if (en.getStatus() == Enrollment.Status.SUSPENDED || active.contains(en.getUserId())) continue;
            if (memberships.isActiveMember(tenantId, en.getUserId())) continue;   // alta posterior a la foto: ya la matriculó su evento
            if (suspend(m, en)) n++;
        }
        return n;
    }

    /** El método MEMBERSHIP del curso; lo crea sin carreras (índice único parcial + ON CONFLICT DO NOTHING) y lo relee. */
    private EnrolMethod method(CourseView c) {
        List<EnrolMethod> found = methods.findByCourseIdAndType(c.id(), EnrolMethod.Type.MEMBERSHIP);
        if (!found.isEmpty()) return found.get(0);
        jdbc.update("""
                INSERT INTO enrol_method (id, tenant_id, course_id, type, name, status, role_code, sort_order)
                VALUES (?, current_setting('app.tenant_id')::uuid, ?, 'MEMBERSHIP', ?, 'ENABLED', ?, 20)
                ON CONFLICT (course_id) WHERE type = 'MEMBERSHIP' DO NOTHING""",
                UUID.randomUUID(), c.id(), METHOD_NAME, EnrollmentService.DEFAULT_ROLE);
        return methods.findByCourseIdAndType(c.id(), EnrolMethod.Type.MEMBERSHIP).get(0);
    }

    /** Matricula o reactiva; {@code true} si cambió algo. Las matrículas MANUAL/SELF/COHORT del usuario no se tocan (otro método). */
    private boolean ensureEnrolled(EnrolMethod m, CourseView c, UUID userId, Enrollment existing) {
        if (existing != null) {
            if (existing.getStatus() == Enrollment.Status.ACTIVE) return false;
            existing.setStatus(Enrollment.Status.ACTIVE);
            enrollments.saveAndFlush(existing);
            enrollment.syncRoles(existing, m, c.nodeId(), false);
            return true;
        }
        Enrollment en = new Enrollment(m.getId(), c.id(), userId, m.getRoleCode(), null);   // del sistema: sin actor, como las de cohorte
        enrollments.saveAndFlush(en);
        enrollment.syncRoles(en, m, c.nodeId(), false);
        return true;
    }

    private boolean suspend(EnrolMethod m, Enrollment en) {
        if (en.getStatus() == Enrollment.Status.SUSPENDED) return false;
        en.setStatus(Enrollment.Status.SUSPENDED);
        enrollments.saveAndFlush(en);
        enrollment.syncRoles(en, m, courses.require(en.getCourseId()).nodeId(), false);
        return true;
    }

    /** Cursos visibles que se pueden escribir: los de solo lectura (periodo cerrado) se saltan hasta que se reabra su periodo. */
    private List<CourseView> visibleSorted() {
        return courses.visibleCourses().stream().filter(c -> !c.readOnly()).sorted(Comparator.comparing(CourseView::id)).toList();
    }

    /** Métodos MEMBERSHIP de cursos que no son de solo lectura (una sola consulta de periodos para todos), por id. */
    private List<EnrolMethod> writableMethods() {
        List<EnrolMethod> all = methods.findByType(EnrolMethod.Type.MEMBERSHIP);
        Set<UUID> readOnly = all.isEmpty() ? Set.of() : courses.readOnlyAmong(all.stream().map(EnrolMethod::getCourseId).toList());
        return all.stream().filter(m -> !readOnly.contains(m.getCourseId())).sorted(Comparator.comparing(EnrolMethod::getId)).toList();
    }

    private static <T> List<List<T>> chunks(List<T> items, int size) {
        return java.util.stream.IntStream.range(0, (items.size() + size - 1) / size)
                .mapToObj(i -> items.subList(i * size, Math.min(items.size(), (i + 1) * size))).toList();
    }

    // ------------------------------------------------------------------ contexto y transacciones

    /** El curso se guardó en la transacción del llamador: la sincronización corre tras su commit (la fila ya es visible). */
    private void afterCommit(UUID courseId) {
        Optional<UUID> tenant = TenantContext.current().filter(id -> !TenantContext.PLATFORM.equals(id));
        if (tenant.isEmpty()) return;
        Runnable task = () -> guarded(tenant.get(), () -> syncCourse(tenant.get(), courseId));
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            task.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { task.run(); }
        });
    }

    /** Un lote: transacción NUEVA bajo la institución (en afterCommit los recursos de la transacción terminada siguen ligados). Nunca propaga. */
    private int batch(UUID tenantId, Supplier<Integer> work) {
        try {
            Integer n = TenantContext.runAs(tenantId, () -> newTx.execute(st -> {
                // Serializa lotes de la misma institución (eventos y repaso): evita altas duplicadas; corta y sin otros bloqueos antes.
                jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended('membership-enrollment-sync:' || ?, 0))", rs -> { }, tenantId.toString());
                return work.get();
            }));
            return n == null ? 0 : n;
        } catch (RuntimeException e) {
            log.warn("Lote de matrícula por membresía no sincronizado en la institución {} ({})", tenantId, describe(e));
            return 0;
        }
    }

    /** Clase de la excepción y de su causa (sin mensaje: puede llevar datos personales). */
    private static String describe(RuntimeException e) {
        return e.getClass().getSimpleName() + (e.getCause() == null ? "" : " <- " + e.getCause().getClass().getSimpleName());
    }

    private void guarded(UUID tenantId, Runnable work) {
        try {
            TenantContext.runAs(tenantId, work);
        } catch (RuntimeException e) {
            log.warn("Matrícula por membresía no sincronizada en la institución {} ({})", tenantId, describe(e));
        }
    }
}
