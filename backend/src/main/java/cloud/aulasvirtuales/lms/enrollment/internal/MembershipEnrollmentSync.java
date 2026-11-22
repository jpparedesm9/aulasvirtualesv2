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
 * Enrollment by membership (spec B §4.4, cohort pattern): one MEMBERSHIP method per course; every current member is enrolled as a
 * student in each visible course and, on ceasing to be a member, their MEMBERSHIP enrollments are SUSPENDED (progress is kept). It does
 * not touch MANUAL/SELF/COHORT enrollments.
 *
 * The listeners run after the commit that triggers them; the work is split into batches (per course or per group of members), each in
 * a NEW, short transaction under the institution, so as not to hold locks over the whole institution. A batch that fails is logged and
 * {@link #repair} fixes it in the periodic sweep; nothing is propagated to the caller. A read-only course (closed term) is not touched,
 * neither to enroll nor to suspend: the first sweep after its term reopens applies what is pending.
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
     * Published by memberships after its commit and without an institution in the context: the event's one is set.
     */
    @EventListener
    public void onMembershipChanged(MembershipChanged e) {
        guarded(e.tenantId(), () -> syncMember(e.tenantId(), e.userId()));
    }

    @EventListener
    public void onCourseCreated(CourseCreated e) { afterCommit(e.courseId()); }

    @EventListener
    public void onCourseVisibilityChanged(CourseVisibilityChanged e) {
        if (e.visible()) afterCommit(e.courseId());   // a course that becomes hidden keeps its enrollments (R7)
    }

    /**
     * Function: repair
     *
     * Safety net (lost events, category visibility changes): called by {@link EnrollmentJobs} WITHOUT an open transaction, under the
     * institution; each course or group of members goes in its batch.
     *
     * Returns:
     *
     *    How many enrollments it changed.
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
     * Repair with a snapshot of current members already taken. The snapshot only decides which members are traversed: each batch re-reads
     * each user's validity INSIDE its transaction, after taking the lock, so an old snapshot never enrolls someone who has already
     * expired nor suspends someone who has become a member again. Public so tests can pin down the race without threads.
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
     * Aligns a user's enrollments with their member status (under the context's institution). The read here only chooses which pass to
     * run; each batch re-reads the validity inside its transaction and under the lock (see {@link #enrolPass}).
     */
    void syncMember(UUID tenantId, UUID userId) {
        if (memberships.isActiveMember(tenantId, userId)) enrolPass(tenantId, userId); else suspendPass(tenantId, userId);
    }

    /**
     * Function: enrolPass
     *
     * Enrolls or reactivates the user in the visible courses; each batch does it only if they are STILL a current member at that moment.
     */
    public int enrolPass(UUID tenantId, UUID userId) {
        int changed = 0;
        for (List<CourseView> chunk : chunks(visibleSorted(), COURSE_CHUNK)) {
            changed += batch(tenantId, () -> {
                if (!memberships.isActiveMember(tenantId, userId)) return 0;   // expired after the decision: nothing is reactivated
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
     * Suspends the user's MEMBERSHIP enrollments; each batch does it only if they are NOT a current member at that moment.
     */
    public int suspendPass(UUID tenantId, UUID userId) {
        int changed = 0;
        for (EnrolMethod m : writableMethods()) {
            changed += batch(tenantId, () -> {
                if (memberships.isActiveMember(tenantId, userId)) return 0;   // became a member again after the decision: not suspended
                return enrollments.findByMethodIdAndUserId(m.getId(), userId).map(en -> suspend(m, en) ? 1 : 0).orElse(0);
            });
        }
        return changed;
    }

    /** Enrolls the current members in a course (new or becoming visible); does nothing if the course is not visible. */
    void syncCourse(UUID tenantId, UUID courseId) {
        Optional<CourseView> course = visibleSorted().stream().filter(c -> c.id().equals(courseId)).findFirst();
        if (course.isEmpty()) return;
        List<UUID> members = memberships.activeMemberIds(tenantId).stream().sorted().toList();
        for (List<UUID> chunk : chunks(members, MEMBER_CHUNK)) {
            batch(tenantId, () -> enrollChunk(tenantId, method(course.get()), course.get(), chunk));
        }
    }

    // ------------------------------------------------------------------ batches

    /** Only enrolls whoever is a current member NOW (fresh read inside the batch, after the lock), not whoever was in the snapshot. */
    private int enrollChunk(UUID tenantId, EnrolMethod m, CourseView c, List<UUID> userIds) {
        List<UUID> current = userIds.stream().filter(u -> memberships.isActiveMember(tenantId, u)).toList();
        if (current.isEmpty()) return 0;
        Map<UUID, Enrollment> existing = enrollments.findByMethodIdAndUserIdIn(m.getId(), current).stream()
                .collect(Collectors.toMap(Enrollment::getUserId, e -> e));
        int n = 0;
        for (UUID userId : current) if (ensureEnrolled(m, c, userId, existing.get(userId))) n++;
        return n;
    }

    /** Suspends the method's enrollments of whoever is no longer a member; re-reads the validity of those not in the sweep's snapshot. */
    private int suspendFormerMembers(UUID tenantId, EnrolMethod m, Set<UUID> active) {
        int n = 0;
        for (Enrollment en : enrollments.findByMethodId(m.getId()).stream().sorted(Comparator.comparing(Enrollment::getId)).toList()) {
            if (en.getStatus() == Enrollment.Status.SUSPENDED || active.contains(en.getUserId())) continue;
            if (memberships.isActiveMember(tenantId, en.getUserId())) continue;   // joined after the snapshot: its event already enrolled them
            if (suspend(m, en)) n++;
        }
        return n;
    }

    /** The course's MEMBERSHIP method; creates it without races (partial unique index + ON CONFLICT DO NOTHING) and re-reads it. */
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

    /** Enrolls or reactivates; {@code true} if anything changed. The user's MANUAL/SELF/COHORT enrollments are not touched (another method). */
    private boolean ensureEnrolled(EnrolMethod m, CourseView c, UUID userId, Enrollment existing) {
        if (existing != null) {
            if (existing.getStatus() == Enrollment.Status.ACTIVE) return false;
            existing.setStatus(Enrollment.Status.ACTIVE);
            enrollments.saveAndFlush(existing);
            enrollment.syncRoles(existing, m, c.nodeId(), false);
            return true;
        }
        Enrollment en = new Enrollment(m.getId(), c.id(), userId, m.getRoleCode(), null);   // system-made: no actor, like the cohort ones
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

    /** Visible courses that can be written: read-only ones (closed term) are skipped until their term reopens. */
    private List<CourseView> visibleSorted() {
        return courses.visibleCourses().stream().filter(c -> !c.readOnly()).sorted(Comparator.comparing(CourseView::id)).toList();
    }

    /** MEMBERSHIP methods of courses that are not read-only (a single terms query for all), by id. */
    private List<EnrolMethod> writableMethods() {
        List<EnrolMethod> all = methods.findByType(EnrolMethod.Type.MEMBERSHIP);
        Set<UUID> readOnly = all.isEmpty() ? Set.of() : courses.readOnlyAmong(all.stream().map(EnrolMethod::getCourseId).toList());
        return all.stream().filter(m -> !readOnly.contains(m.getCourseId())).sorted(Comparator.comparing(EnrolMethod::getId)).toList();
    }

    private static <T> List<List<T>> chunks(List<T> items, int size) {
        return java.util.stream.IntStream.range(0, (items.size() + size - 1) / size)
                .mapToObj(i -> items.subList(i * size, Math.min(items.size(), (i + 1) * size))).toList();
    }

    // ------------------------------------------------------------------ context and transactions

    /** The course was saved in the caller's transaction: the sync runs after its commit (the row is already visible). */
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

    /** A batch: a NEW transaction under the institution (in afterCommit the finished transaction's resources are still bound). Never propagates. */
    private int batch(UUID tenantId, Supplier<Integer> work) {
        try {
            Integer n = TenantContext.runAs(tenantId, () -> newTx.execute(st -> {
                // Serializes batches of the same institution (events and sweep): avoids duplicate inserts; short and with no other locks before it.
                jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended('membership-enrollment-sync:' || ?, 0))", rs -> { }, tenantId.toString());
                return work.get();
            }));
            return n == null ? 0 : n;
        } catch (RuntimeException e) {
            log.warn("Lote de matrícula por membresía no sincronizado en la institución {} ({})", tenantId, describe(e));
            return 0;
        }
    }

    /** Class of the exception and of its cause (no message: it may carry personal data). */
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
