package cloud.aulasvirtuales.lms.certificate.internal;

import cloud.aulasvirtuales.lms.certificate.internal.CertificateEvaluator.ParticipantStatus;
import cloud.aulasvirtuales.lms.certificate.internal.CheckQueue.Check;
import cloud.aulasvirtuales.lms.certificate.internal.CheckQueue.Pending;
import cloud.aulasvirtuales.lms.certificate.internal.IssuedStore.Issued;
import cloud.aulasvirtuales.lms.certificate.internal.OrderStore.Kind;
import cloud.aulasvirtuales.lms.certificate.internal.OrderStore.Order;
import cloud.aulasvirtuales.lms.enrollment.Enrollments;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityCell;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityColumn;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.Closed;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.State;
import cloud.aulasvirtuales.lms.grading.ActivityGrades;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: CertificateJobs
 *
 * Trabajos del certificado por institución (bajo el {@code TenantContext}, sin usuario): barrido de cierres de actividades, cola de
 * re-evaluación y órdenes en bloque. Cada uno toma el bloqueo asesor {@code certificate-jobs:} seguido del id de la institución, dentro
 * de su transacción, como {@code MaterialJobs}: la instancia que no lo obtiene omite la vuelta.
 *
 * Emitir y regenerar abren su propia transacción y conexión ({@link IssuanceService}); aquí se llaman con la transacción del trabajo
 * suspendida, para que un fallo de una persona no deje esa transacción marcada para deshacer.
 */
@Component
public class CertificateJobs {

    /** Espera tras el primer fallo de la cola; se duplica en cada fallo siguiente hasta {@link #MAX_RETRY_DELAY}. */
    static final Duration FIRST_RETRY_DELAY = Duration.ofSeconds(30);
    static final Duration MAX_RETRY_DELAY = Duration.ofHours(1);
    /**
     * Tiempo desde el último acto de la persona durante el que se sigue reintentando (un corte del almacén o una rotación de
     * credenciales no le cuestan el certificado); pasado, la fila se abandona con un ERROR.
     */
    static final Duration RETRY_BUDGET = Duration.ofHours(24);

    private static final Logger log = LoggerFactory.getLogger(CertificateJobs.class);

    private final JdbcTemplate jdbc;
    private final CheckQueue queue;
    private final OrderStore orders;
    private final CertificateConfigStore configs;
    private final CertificateEvaluator evaluator;
    private final IssuanceService issuance;
    private final IssuedStore issued;
    private final Enrollments enrollments;
    private final ActivityGrades activities;
    private final CertificateClock clock;
    /** Transacción corta y propia (una persona de la cola, el avance de una orden). */
    private final TransactionTemplate own;
    /** Sin transacción: suspende la del trabajo mientras se emite o regenera. */
    private final TransactionTemplate outside;

    CertificateJobs(JdbcTemplate jdbc, CheckQueue queue, OrderStore orders, CertificateConfigStore configs, CertificateEvaluator evaluator,
                    IssuanceService issuance, IssuedStore issued, Enrollments enrollments,
                    ActivityGrades activities, CertificateClock clock, PlatformTransactionManager txm) {
        this.jdbc = jdbc;
        this.queue = queue;
        this.orders = orders;
        this.configs = configs;
        this.evaluator = evaluator;
        this.issuance = issuance;
        this.issued = issued;
        this.enrollments = enrollments;
        this.activities = activities;
        this.clock = clock;
        this.own = new TransactionTemplate(txm);
        this.own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.outside = new TransactionTemplate(txm);
        this.outside.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    }

    /**
     * Function: sweepClosedAssignments
     *
     * Revisa los cierres de actividades calificables vivas (tareas y cuestionarios), de cursos con la aprobación activa, que cayeron en
     * {@code (closed_until, now]}; luego {@code closed_until = now}. Según el cierre ({@link Closed}):
     *   - general con {@code everyone} (el de un cuestionario): encola a todos los estudiantes del curso, también a quien ya rindió,
     *       porque su nota acaba de volverse visible;
     *   - por persona ({@code userId}, la excepción de un cuestionario): encola solo a esa persona, si es estudiante del curso;
     *   - si no (el de una tarea: corte o, si no hay, entrega): encola a los estudiantes sin entrega.
     * Todas las actividades vivas, obligatorias o no: todas cuentan en la nota oficial del calificador (★ spec frente E §10) y
     * vencer una sin entregar la resuelve con 0. Cada persona se encola una sola vez por curso y vuelta, aunque le toquen varios
     * cierres. El primer uso solo fija {@code closed_until = now}: los cierres anteriores no cuentan. Devuelve cuántas filas encoló.
     */
    @Transactional
    public int sweepClosedAssignments(Instant now) {
        if (!locked()) return 0;
        Optional<Instant> since = queue.closedUntil();
        if (since.isEmpty()) {
            queue.closeUntil(now);
            return 0;
        }
        if (!now.isAfter(since.get())) return 0;
        Map<UUID, List<Closed>> closedByCourse = new LinkedHashMap<>();
        for (Closed a : activities.closedBetween(since.get(), now)) {
            closedByCourse.computeIfAbsent(a.courseId(), c -> new ArrayList<>()).add(a);
        }
        int enqueued = 0;
        for (Map.Entry<UUID, List<Closed>> course : closedByCourse.entrySet()) {
            UUID courseId = course.getKey();
            if (!configs.find(courseId).map(CertificateConfig::approval).orElse(false)) continue;
            Set<UUID> live = activities.columns(courseId, now).stream().filter(ActivityColumn::live).map(ActivityColumn::itemId)
                    .collect(Collectors.toSet());
            List<Closed> closings = course.getValue().stream().filter(a -> live.contains(a.itemId())).toList();
            if (closings.isEmpty()) continue;
            Set<UUID> students = new LinkedHashSet<>(enrollments.studentIdsAnyState(courseId));
            Set<UUID> toCheck = new HashSet<>();
            Set<UUID> withoutSubmissionItems = new LinkedHashSet<>();
            for (Closed a : closings) {
                if (a.everyone()) toCheck.addAll(students);
                else if (a.userId() == null) withoutSubmissionItems.add(a.itemId());
                else if (students.contains(a.userId())) toCheck.add(a.userId());
            }
            if (!withoutSubmissionItems.isEmpty()) {
                // una consulta para todo el curso: sin entrega ni nota = cerrada sin entrega (o cerrándose justo ahora)
                activities.cells(courseId, students, now).forEach((user, cells) -> {
                    for (UUID item : withoutSubmissionItems) {
                        ActivityCell cell = cells.get(item);
                        if (cell != null && (cell.state() == State.MISSED || cell.state() == State.PENDING)) toCheck.add(user);
                    }
                });
            }
            enqueued += queue.enqueue(courseId, toCheck);
        }
        queue.closeUntil(now);
        return enqueued;
    }

    /**
     * Function: processChecks
     *
     * Re-evalúa hasta {@code max} personas de la cola, de la más antigua a la más nueva, cada una en su transacción con su fila
     * bloqueada ({@code FOR UPDATE SKIP LOCKED}): emite cada tipo que cumple y del que no tiene ningún certificado en el curso,
     * vigente ni revocado, y borra la fila; quien ya no es estudiante del curso, o un curso sin tipos activos, solo se borra. Si emitir
     * falla, un intento más y la fila espera antes del siguiente ({@link #retryDelay}); pasado {@link #RETRY_BUDGET} desde que se encoló,
     * se borra con un ERROR. Solo toma las filas cuya espera se cumplió. Devuelve cuántos emitió.
     */
    @Transactional
    public int processChecks(int max) {
        if (!locked()) return 0;
        Map<UUID, List<UUID>> byCourse = new LinkedHashMap<>();
        for (Check c : queue.due(clock.now(), max)) byCourse.computeIfAbsent(c.courseId(), k -> new ArrayList<>()).add(c.userId());
        int count = 0;
        for (Map.Entry<UUID, List<UUID>> course : byCourse.entrySet()) {
            UUID courseId = course.getKey();
            CertificateConfig config = configs.find(courseId).orElseGet(() -> CertificateConfig.disabled(courseId));
            Set<UUID> students = new HashSet<>(enrollments.studentIdsAnyState(courseId));
            for (UUID user : course.getValue()) {
                Integer issuedNow = own.execute(s -> check(config, students, user));
                count += issuedNow == null ? 0 : issuedNow;
            }
        }
        return count;
    }

    /** Una persona de la cola, en la transacción propia que retiene su fila hasta borrarla (un acto concurrente espera y la recrea). */
    private int check(CertificateConfig config, Set<UUID> students, UUID user) {
        UUID courseId = config.courseId();
        Optional<Pending> pending = queue.lock(courseId, user);
        if (pending.isEmpty()) return 0;
        if (!config.enabled() || !students.contains(user)) {
            queue.delete(courseId, user);
            return 0;
        }
        try {
            int n = suspended(() -> {
                ParticipantStatus status = evaluator.evaluate(config, List.of(user), clock.now()).get(user);
                return issueQualified(courseId, status, issued.issuedTypes(courseId, List.of(user)).getOrDefault(user, Set.of()), null, null);
            });
            queue.delete(courseId, user);
            return n;
        } catch (RuntimeException e) {
            Instant now = clock.now();
            int attempts = pending.get().attempts() + 1;
            if (!now.isBefore(pending.get().enqueuedAt().plus(RETRY_BUDGET))) {
                queue.delete(courseId, user);
                log.error("Emisión automática abandonada tras {} intentos en {} (institución {}, curso {}, persona {}): {}",
                        attempts, RETRY_BUDGET, TenantContext.require(), courseId, user, e.toString());
            } else {
                Duration delay = retryDelay(pending.get().attempts());
                queue.failed(courseId, user, now.plus(delay));
                log.warn("Emisión automática fallida (institución {}, curso {}, persona {}, intento {}); se reintentará en {}: {}",
                        TenantContext.require(), courseId, user, attempts, delay, e.toString());
            }
            return 0;
        }
    }

    /**
     * Function: retryDelay
     *
     * Espera tras un fallo cuando ya hubo {@code previousFailures}: 30 s, 1 min, 2 min, 4 min… hasta una hora.
     */
    static Duration retryDelay(int previousFailures) {
        int doublings = Math.min(previousFailures, 16);   // 30 s · 2^16 ya pasa de la hora: sin desbordar
        Duration delay = FIRST_RETRY_DELAY.multipliedBy(1L << doublings);
        return delay.compareTo(MAX_RETRY_DELAY) > 0 ? MAX_RETRY_DELAY : delay;
    }

    /**
     * Function: processOrders
     *
     * Avanza las órdenes sin terminar, de la más antigua a la más nueva, hasta {@code maxItems} personas en total; el avance de cada
     * persona se confirma al momento (la gestión lo consulta mientras tanto). Devuelve cuántas personas procesó.
     */
    @Transactional
    public int processOrders(int maxItems) {
        if (!locked()) return 0;
        int left = maxItems;
        for (Order o : orders.open()) {
            if (left <= 0) break;
            int from = Math.min(o.next(), o.userIds().size());
            List<UUID> slice = o.userIds().subList(from, Math.min(from + left, o.userIds().size()));
            left -= slice.size();
            run(o, slice);
        }
        return maxItems - left;
    }

    private void run(Order o, List<UUID> slice) {
        int done = o.done();
        int failed = o.failed();
        int total = o.userIds().size();
        if (slice.isEmpty()) {
            progress(o.id(), done, failed, true);
            return;
        }
        Map<UUID, ParticipantStatus> statuses = Map.of();
        Map<UUID, Set<CertificateType>> had = Map.of();
        if (o.kind() == Kind.ISSUE_QUALIFIED) {
            CertificateConfig config = configs.find(o.courseId()).orElseGet(() -> CertificateConfig.disabled(o.courseId()));
            Set<UUID> students = new HashSet<>(enrollments.studentIdsAnyState(o.courseId()));
            List<UUID> eligible = slice.stream().filter(students::contains).toList();
            statuses = suspended(() -> evaluator.evaluate(config, eligible, clock.now()));
            had = issued.issuedTypes(o.courseId(), eligible);
        }
        for (UUID user : slice) {
            boolean ok;
            if (o.kind() == Kind.REGENERATE) {
                ok = regenerateAll(o, user);
            } else {
                ParticipantStatus status = statuses.get(user);
                Set<CertificateType> mine = had.getOrDefault(user, Set.of());
                ok = status == null || attempt(o, user, () -> suspended(() -> issueQualified(o.courseId(), status, mine, o.type(), o.requestedBy())));
            }
            if (ok) done++;
            else failed++;
            progress(o.id(), done, failed, done + failed >= total);
        }
    }

    /** Regenera los certificados vigentes de la persona en el curso (del tipo de la orden o de los dos); uno que ya no lo está, se omite. */
    private boolean regenerateAll(Order o, UUID user) {
        List<Issued> valid = issued.valid(o.courseId(), List.of(user), o.type());
        boolean ok = true;
        for (Issued c : valid) {
            ok &= attempt(o, user, () -> suspended(() -> {
                try {
                    issuance.regenerate(c.id(), o.requestedBy());
                } catch (DomainException e) {
                    if (e.code() != ErrorCode.CERTIFICATE_REVOKED) throw e;   // revocado entretanto: nada que regenerar
                }
                return 0;
            }));
        }
        return ok;
    }

    private static boolean attempt(Order o, UUID user, Supplier<Integer> work) {
        try {
            work.get();
            return true;
        } catch (RuntimeException e) {
            log.warn("Orden de certificados {} ({}): falló la persona {}: {}", o.id(), o.kind(), user, e.toString());
            return false;
        }
    }

    /**
     * Emite a la persona cada tipo (el de {@code only}, o los dos si es nulo) que cumple y del que no tiene ningún certificado en el curso,
     * vigente ni revocado ({@code had}); devuelve cuántos emitió. Uno que otra emisión acabó de crear (409) cuenta como hecho.
     */
    private int issueQualified(UUID courseId, ParticipantStatus status, Set<CertificateType> had, CertificateType only, UUID actor) {
        int n = 0;
        for (CertificateType type : CertificateType.values()) {
            if (only != null && type != only) continue;
            Outcome outcome = type == CertificateType.PARTICIPATION ? status.participation() : status.approval();
            if (outcome != Outcome.QUALIFIED || had.contains(type)) continue;
            try {
                issuance.issue(courseId, status.userId(), type, false, null, actor);
                n++;
            } catch (DomainException e) {
                if (e.code() != ErrorCode.CERTIFICATE_ALREADY_ISSUED) throw e;
            }
        }
        return n;
    }

    private void progress(UUID orderId, int done, int failed, boolean finished) {
        own.executeWithoutResult(s -> orders.progress(orderId, done, failed, finished));
    }

    private <T> T suspended(Supplier<T> work) { return outside.execute(s -> work.get()); }

    private boolean locked() {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT pg_try_advisory_xact_lock(hashtextextended('certificate-jobs:' || coalesce(current_setting('app.tenant_id', true), ''), 0))",
                Boolean.class));
    }
}
