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
 * Per-institution certificate jobs (under the {@code TenantContext}, no user): sweep of activity closes, re-evaluation queue and
 * bulk orders. Each one takes the advisory lock {@code certificate-jobs:} followed by the institution id, inside
 * its transaction, like {@code MaterialJobs}: the instance that does not get it skips the round.
 *
 * Issuing and regenerating open their own transaction and connection ({@link IssuanceService}); here they are called with the job's
 * transaction suspended, so that one person's failure does not leave that transaction marked for rollback.
 */
@Component
public class CertificateJobs {

    /** Wait after the queue's first failure; it doubles on each following failure up to {@link #MAX_RETRY_DELAY}. */
    static final Duration FIRST_RETRY_DELAY = Duration.ofSeconds(30);
    static final Duration MAX_RETRY_DELAY = Duration.ofHours(1);
    /**
     * Time since the person's last action during which retrying continues (a store outage or a credential rotation does not
     * cost them the certificate); after that, the row is abandoned with an ERROR.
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
    /** Short, dedicated transaction (one person from the queue, an order's progress). */
    private final TransactionTemplate own;
    /** No transaction: suspends the job's own while issuing or regenerating. */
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
     * Reviews the closes of live gradable activities (assignments and quizzes), of courses with approval enabled, that fell in
     * {@code (closed_until, now]}; then {@code closed_until = now}. Depending on the close ({@link Closed}):
     *   - general with {@code everyone} (a quiz's): enqueues all the course's students, also those who already took it,
     *       because their grade has just become visible;
     *   - per person ({@code userId}, a quiz's exception): enqueues only that person, if they are a student of the course;
     *   - otherwise (an assignment's: cutoff or, if none, due date): enqueues students with no submission.
     * All live activities, required or not: all count toward the grader's official grade (★ spec front E §10) and
     * expiring one without a submission resolves it as 0. Each person is enqueued only once per course and round, even if several
     * closes apply to them. The first use only sets {@code closed_until = now}: earlier closes do not count. Returns how many rows it enqueued.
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
                // one query for the whole course: no submission and no grade = closed without submission (or closing right now)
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
     * Re-evaluates up to {@code max} people from the queue, oldest to newest, each in its own transaction with its row
     * locked ({@code FOR UPDATE SKIP LOCKED}): issues each type that is met and of which they have no certificate in the course,
     * current or revoked, and deletes the row; someone who is no longer a student of the course, or a course with no active types, is only deleted. If issuing
     * fails, one more attempt and the row waits before the next ({@link #retryDelay}); past {@link #RETRY_BUDGET} since it was enqueued,
     * it is deleted with an ERROR. It only takes rows whose wait has elapsed. Returns how many it issued.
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

    /** One person from the queue, in the dedicated transaction that holds their row until it is deleted (a concurrent action waits and recreates it). */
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
     * Wait after a failure when there have already been {@code previousFailures}: 30 s, 1 min, 2 min, 4 min… up to one hour.
     */
    static Duration retryDelay(int previousFailures) {
        int doublings = Math.min(previousFailures, 16);   // 30 s · 2^16 already exceeds an hour: no overflow
        Duration delay = FIRST_RETRY_DELAY.multipliedBy(1L << doublings);
        return delay.compareTo(MAX_RETRY_DELAY) > 0 ? MAX_RETRY_DELAY : delay;
    }

    /**
     * Function: processOrders
     *
     * Advances unfinished orders, oldest to newest, up to {@code maxItems} people in total; each person's progress is committed
     * right away (management reads it in the meantime). Returns how many people it processed.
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

    /** Regenerates the person's current certificates in the course (of the order's type or both); one that is no longer current is skipped. */
    private boolean regenerateAll(Order o, UUID user) {
        List<Issued> valid = issued.valid(o.courseId(), List.of(user), o.type());
        boolean ok = true;
        for (Issued c : valid) {
            ok &= attempt(o, user, () -> suspended(() -> {
                try {
                    issuance.regenerate(c.id(), o.requestedBy());
                } catch (DomainException e) {
                    if (e.code() != ErrorCode.CERTIFICATE_REVOKED) throw e;   // revoked in the meantime: nothing to regenerate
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
     * Issues the person each type (the one in {@code only}, or both if null) that is met and of which they have no certificate in the course,
     * current or revoked ({@code had}); returns how many it issued. One that another issuance just created (409) counts as done.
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
