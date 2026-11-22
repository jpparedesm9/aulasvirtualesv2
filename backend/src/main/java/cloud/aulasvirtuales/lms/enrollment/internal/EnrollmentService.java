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
 * Moodle-style enrolment: the *method* decides how one gets into the course (manual, self-service, cohort, membership) and the
 * *enrolment* is a user's participation, with a status and a date window. Implements {@link Enrollments} for the other modules.
 *
 * Actual access is given by a course role assigned on the course node with origin {@code enrol} and the enrolment id as the reference:
 * that way each method cleans up only its own, and the user keeps access while they have another valid enrolment
 * ({@link #syncRoles} maintains that grant and the {@code effective} flag).
 *
 * About:
 *
 *    - User writes require permission and then the read-only gate ({@code CourseView.requireWritable}); the system paths
 *      (cohorts, memberships, reconciliation) do not go through the enrolling permissions.
 *    - Whoever is restricted to their own groups can neither enrol nor import ({@link #requireEnrolWrite}).
 *    - The self-enrolment key is verified outside the transaction (Argon2) and the attempt is throttled per user and method
 *      ({@link #throttleKey}); see {@link SelfEnrolment}.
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
    /** Cap on key verifications (one KDF each) per self-enrolment request. */
    static final int MAX_KEY_CHECKS_PER_REQUEST = 5;

    /**
     * Class: MethodSpec
     *
     * Input data to create or edit an enrolment method. Null fields mean «no change» when editing.
     *
     * About:
     *
     *    - {@code periodSeconds} and {@code maxEnrolled}: 0 removes them (no duration / no cap); negative is {@code VALIDATION}.
     *    - {@code key}: only on SELF methods; an empty string removes the key, otherwise its hash is stored.
     *    - {@code clearAvailability} removes the availability window and {@code clearGroup} the target group.
     */
    public record MethodSpec(EnrolMethod.Type type, String name, String roleCode, Long periodSeconds, Instant availableFrom,
                             Instant availableTo, String key, Integer maxEnrolled, UUID cohortId, EnrolMethod.Action expiryAction,
                             EnrolMethod.Action removedAction, Boolean enabled, boolean clearAvailability, UUID groupId, boolean clearGroup) { }

    /**
     * Class: Participant
     *
     * A row of the participants list: the enrolment with its user, its method and the person's groups.
     */
    public record Participant(Enrollment enrollment, UserAccount user, EnrolMethod method, List<GroupRef> groups) { }

    /**
     * Class: MyCourse
     *
     * A course of «Mis cursos»: the course, the person's roles in it and when their access ends (null if it does not expire).
     */
    public record MyCourse(CourseView course, List<String> roles, Instant endsAt) { }

    /**
     * Class: SelfOption
     *
     * Self-service option seen by someone not yet enrolled: whether it requires a key, whether it is within its window ({@code open}),
     * whether it reached its cap ({@code full}) and whether the person is already enrolled through that method.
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

    // ================================================================== enrolment methods

    /**
     * Function: onCourseCreated
     *
     * Like Moodle's {@code add_default_instance}: every course is born with manual enrolment and a disabled self-service method
     * (default role {@code student}).
     *
     * Parameters:
     *
     *    event - Course-created event.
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
     * Creates an enrolment method in the course. Requires {@code enrol:config}; if the method carries a target group, also
     * {@code group:manage} without restriction.
     *
     * Rules: the MEMBERSHIP type is not created here (only by the membership sync); there can be only one MANUAL method per course; a
     * COHORT method requires an existing cohort and the same cohort is not repeated in the course.
     *
     * Parameters:
     *
     *    courseId - Course of the method.
     *    spec     - Method data.
     *
     * Throws:
     *
     *    DomainException with {@code VALIDATION} (missing type or MEMBERSHIP, nonexistent role, missing cohort) or {@code CONFLICT}
     *    (second MANUAL or repeated cohort), besides {@code FORBIDDEN} and {@code COURSE_READ_ONLY}.
     */
    public EnrolMethod createMethod(UUID courseId, MethodSpec spec) {
        CourseView c = courses.require(courseId);
        require(Capabilities.ENROL_CONFIG, c);
        requireTargetWrite(courseId, spec);
        c.requireWritable();
        if (spec.type() == null) throw new DomainException(ErrorCode.VALIDATION);
        if (spec.type() == EnrolMethod.Type.MEMBERSHIP) throw new DomainException(ErrorCode.VALIDATION);   // only created by the membership sync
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
     * Edits an enrolment method. The type and the cohort cannot be changed ({@code VALIDATION}) and the MEMBERSHIP method is protected
     * ({@code ENROLMENT_PROTECTED}). If the enabled status changes, the roles of all its enrolments are re-evaluated, and if the
     * target group changes, the course's groups are reconciled.
     *
     * Parameters:
     *
     *    courseId - Course of the method.
     *    methodId - Method to edit.
     *    spec     - Changes; null fields are left untouched.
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
     * Deletes the method and revokes the roles of all its enrolments (the rows go away through ON DELETE CASCADE).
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
     * Deleting a cohort unenrols its members from every course it is connected to: it is rejected if any of them is read-only.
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

    /** Setting or removing the target group is writing groups: besides {@code enrol:config}, {@code group:manage} without restriction. */
    private void requireTargetWrite(UUID courseId, MethodSpec spec) {
        if (spec.groupId() != null || spec.clearGroup()) groups.requirePlacement(courseId);
    }

    /** The target group only applies to SELF and COHORT and must belong to this course; {@code clearGroup} removes it. */
    private void applyTarget(EnrolMethod m, MethodSpec s) {
        if (s.clearGroup()) {
            m.setGroupId(null);      // removing wins if both arrive
        } else if (s.groupId() != null) {
            if (m.getType() != EnrolMethod.Type.SELF && m.getType() != EnrolMethod.Type.COHORT) throw new DomainException(ErrorCode.VALIDATION);
            groups.requireTarget(m.getCourseId(), s.groupId());
            m.setGroupId(s.groupId());
        }
    }

    // ================================================================== manual enrolment

    /**
     * Function: enrol
     *
     * Enrols (or updates the enrolment of) each user with the course's manual method, all or nothing. Idempotent. Requires
     * {@code enrol:manage} without group restriction and that the course is not read-only.
     *
     * Parameters:
     *
     *    courseId  - Target course.
     *    userIds   - People to enrol.
     *    roleCode  - Course role; null or blank uses the manual method's.
     *    startsAt  - Start of the window; null = no start.
     *    endsAt    - End of the window; null = no end (or start plus the method's period, if it has one).
     *    suspended - Creates or leaves the enrolment suspended.
     *
     * Returns:
     *
     *    The resulting enrolments, in the order of {@code userIds}.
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
     * Enrols several people and places them in the group, all or nothing: if a method membership protects any of them
     * ({@code GROUP_MEMBERSHIP_PROTECTED}, 409) no enrolment is written. Additionally requires {@code group:manage} without restriction.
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
     * Manual enrolment of one person from the bulk upload ({@code Roster.enrol}), with the gates of {@link #enrolAll}: permission first
     * ({@code enrol:manage} without restriction and, with a group, {@code group:manage}) and then the read-only 409.
     *
     * If they already have the manual enrolment, no other is created nor is it changed (role, dates and status stay: uploading the same
     * file again does not reactivate a suspension); the group is applied anyway, with the rules of adding by hand.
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
     * Places the person in the group with the same operation as adding by hand; 409 if a method membership holds them.
     */
    private void placeOrFail(UUID courseId, UUID groupId, UUID userId) {
        if (CourseGroupService.PROTECTED.equals(groups.place(courseId, groupId, List.of(userId)).get(0).outcome())) {
            throw new DomainException(ErrorCode.GROUP_MEMBERSHIP_PROTECTED);
        }
    }

    /**
     * Function: enrolInternal
     *
     * Core of the manual enrolment, without checking permissions: creates or updates it (role, window and status), grants or removes the
     * course role ({@link #syncRoles}) and reconciles the person's groups.
     *
     * If {@code endsAt} is null and the manual method defines a period, the end is the start (or now) plus that period.
     *
     * Throws:
     *
     *    DomainException with {@code VALIDATION} (nonexistent role or end not after the start) or {@code NOT_FOUND} (nonexistent user).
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
     * Bulk import with the manual method: reports row by row; with {@code dryRun} it only validates (preview). Requires the same
     * permissions as enrolling, also for the preview.
     *
     * Parameters:
     *
     *    courseId - Target course.
     *    rows     - Rows already read from the CSV ({@link EnrolmentCsv}).
     *    dryRun   - If true, writes nothing.
     */
    public List<ImportResult> importRows(UUID courseId, List<EnrolmentCsv.Row> rows, boolean dryRun) {
        CourseView c = courses.require(courseId);
        requireEnrolWrite(c);      // also the preview
        boolean withGroups = rows.stream().anyMatch(r -> r.group() != null && !r.group().isBlank());
        if (withGroups) requirePlacement(c);      // before writing anything: 403 for the whole request
        c.requireWritable();
        CourseGroupService.Lookup lookup = withGroups ? groups.lookup(courseId) : null;      // once per import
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
     * Edits an enrolment (suspended status, role or window) and re-evaluates its course role. Requires {@code enrol:manage} without
     * group restriction and that the course is not read-only.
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
        if (roleChanged) groups.reconcileTargets(courseId, e.getUserId());      // teacher ↔ student changes how many groups it admits
        // the membership belongs to the person, not to the enrolment; removing wins if both arrive
        if (clearGroup) groups.clearMemberships(courseId, e.getUserId());
        else if (groupId != null) placeOrFail(courseId, groupId, e.getUserId());
        return e;
    }

    /**
     * Function: unenrol
     *
     * Unenrols an enrolment: deletes it and revokes its course role; the group is readjusted (see {@code CourseGroupService.onEnrollmentsRemoved}).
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
     * Deletes the enrolment and revokes its role; the caller readjusts the group (in one go, if there are several).
     */
    private void removeRow(Enrollment e, long courseNodeId) {
        if (e.isEffective()) permissions.unassignRole(e.getUserId(), courseNodeId, SOURCE, e.getId().toString());
        enrollments.delete(e);
        enrollments.flush();
    }

    // ================================================================== self-service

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

    /** A key already checked outside the transaction: against which hash it was checked and whether it matched. */
    public record KeyCheck(String keyHash, boolean matches) { }

    /** What a step of {@link #selfEnrol} yields: the enrolment, or the method (with its hash) against which the key still has to be checked. */
    public record SelfEnrolStep(Enrollment enrollment, UUID methodId, String keyHash) {
        static SelfEnrolStep done(Enrollment enrollment) { return new SelfEnrolStep(enrollment, null, null); }

        static SelfEnrolStep check(EnrolMethod method) { return new SelfEnrolStep(null, method.getId(), method.getKeyHash()); }

        public boolean done() { return enrollment != null; }
    }

    /**
     * Function: selfEnrol
     *
     * One step of self-enrolment; {@link SelfEnrolment} repeats it. Nothing expensive is computed here: checking the key is an Argon2
     * and is done outside the transaction.
     *
     * If it is necessary to know whether the key is valid for a method and {@code checked} does not carry it (or carries it for another
     * hash: the key was changed in the meantime), nothing is written and what to check is returned; the attempt counts toward the key
     * throttle at that moment, once per computation. With what is needed already checked, it decides just as if it had computed it here.
     *
     * Rules: requires {@code enrol:self} and a visible course; it is idempotent if the person is already enrolled through an available
     * self-service method; a suspension in the course (through any method) cannot be bypassed with a new enrolment; the open methods
     * are tried in interface order and, at most, {@link #MAX_KEY_CHECKS_PER_REQUEST} keys per request (the rest count as incorrect,
     * without KDF); a teacher restricted to their group does not enter another one on their own.
     *
     * Parameters:
     *
     *    courseId - Course to enter.
     *    methodId - Chosen method; null tries all the enabled self-service ones.
     *    key      - Key given by the person, or null.
     *    checked  - Keys already checked per method.
     *
     * Returns:
     *
     *    The resulting enrolment, or the method against which the key still has to be checked.
     *
     * Throws:
     *
     *    DomainException with {@code ENROLMENT_CLOSED}, {@code ENROLMENT_KEY_INVALID}, {@code ENROLMENT_FULL}, {@code RATE_LIMITED}
     *    (too many key attempts), {@code FORBIDDEN} or {@code COURSE_READ_ONLY}.
     */
    public SelfEnrolStep selfEnrol(UUID courseId, UUID methodId, String key, Map<UUID, KeyCheck> checked) {
        UUID me = userId();
        CourseView c = visibleCourse(courseId, me);
        if (!permissions.has(me, Capabilities.ENROL_SELF, c.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        c.requireWritable();
        Instant now = Instant.now();
        // Interface order (sort_order, created_at): deterministic, so that the cap on key verifications is deterministic too.
        List<EnrolMethod> candidates = methods.findByCourseIdOrderBySortOrderAscCreatedAtAsc(courseId).stream()
                .filter(m -> m.getType() == EnrolMethod.Type.SELF)
                .filter(EnrolMethod::isEnabled).filter(m -> methodId == null || m.getId().equals(methodId)).toList();
        if (candidates.isEmpty()) throw new DomainException(ErrorCode.ENROLMENT_CLOSED);
        // If already enrolled through an available self-service method, the operation is idempotent.
        for (EnrolMethod m : candidates) {
            Optional<Enrollment> existing = enrollments.findByMethodIdAndUserId(m.getId(), me);
            if (existing.isPresent()) {
                if (existing.get().getStatus() == Enrollment.Status.SUSPENDED) throw new DomainException(ErrorCode.ENROLMENT_CLOSED);
                return SelfEnrolStep.done(existing.get());
            }
        }
        // A suspension in the course, through any method, cannot be bypassed with a new enrolment.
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
                // Methods with a per-course key have no limit: past the cap, the rest count as an incorrect key, without KDF.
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
        // A teacher restricted to their group does not enter another one on their own: the method's target would make her a member of it
        // (she keeps her manual groups) and she would start seeing and grading its students.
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
     * Unenrolling oneself from a course entered through self-service (approx. {@code enrol/self:unenrolself}). A suspended enrolment (or
     * an expired one that suspends instead of unenrolling) is not deleted by unenrolling oneself, because {@link #selfEnrol} would create
     * another active one.
     *
     * Throws:
     *
     *    DomainException with {@code FORBIDDEN} if there were only enrolments that cannot be deleted this way, or {@code NOT_FOUND} if there were none.
     */
    public void selfUnenrol(UUID courseId) {
        UUID me = userId();
        CourseView c = courses.require(courseId);
        c.requireWritable();   // no prior capability to check: unenrolling oneself belongs to whoever is enrolled
        Instant now = Instant.now();
        int removed = 0;
        boolean refused = false;
        for (Enrollment e : enrollments.findByCourseIdAndUserId(courseId, me)) {
            EnrolMethod m = methods.findById(e.getMethodId()).orElseThrow();
            if (m.getType() != EnrolMethod.Type.SELF) continue;
            // A suspension (or an expiry that suspends) is not deleted by unenrolling oneself: selfEnrol would create another active enrolment.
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
     * Self-service key throttle: counts the attempts per user and method in a 10-minute window and, past
     * {@code MAX_KEY_ATTEMPTS}, responds {@code RATE_LIMITED}.
     */
    private void throttleKey(UUID userId, UUID methodId) {
        AtomicInteger n = keyFailures.get(userId + "|" + methodId, k -> new AtomicInteger());
        if (n.incrementAndGet() > MAX_KEY_ATTEMPTS) throw new DomainException(ErrorCode.RATE_LIMITED);
    }

    // ================================================================== queries

    /**
     * Function: participants
     *
     * Participants of the course, one row per enrolment. Requires {@code enrol:view}.
     *
     * Parameters:
     *
     *    courseId - Course.
     *    role     - Filter by course role.
     *    status   - Filter by enrolment status.
     *    query    - Text search over the person.
     *    group    - null = all, {@link CourseGroups#NO_GROUP} = no group, any other value = that group (empty if the viewer cannot see it).
     *
     * A restricted teacher does not see the student rows of other groups; teacher rows are not filtered.
     */
    @Transactional(readOnly = true)
    public List<Participant> participants(UUID courseId, String role, Enrollment.Status status, String query, UUID group) {
        CourseView c = courses.require(courseId);
        require(Capabilities.ENROL_VIEW, c);
        UUID me = userId();
        boolean restricted = courseGroups.isRestricted(me, c);        // resolved only once per request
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
        // a restricted viewer receives neither the id nor the name of the groups they cannot see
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

    /** Users the teacher can enrol: bounded search, marking those already enrolled. With the same guard as enrolling. */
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
     * Courses of the authenticated person with a valid enrolment, excluding those hidden from them, with their roles and when their
     * access ends (null if any of their enrolments does not expire), ordered by name.
     */
    @Transactional(readOnly = true)
    public List<MyCourse> myCourses() {
        UUID me = userId();
        Map<UUID, List<Enrollment>> byCourse = enrollments.findByUserIdAndEffectiveTrue(me).stream()
                .collect(Collectors.groupingBy(Enrollment::getCourseId));
        // The hidden ones are computed in one go: `isHiddenFor` per course re-read all the categories on every iteration.
        Set<UUID> hidden = courses.hiddenForAmong(byCourse.keySet(), me);
        List<MyCourse> out = new ArrayList<>();
        for (CourseView c : courses.findAll(byCourse.keySet())) {
            if (hidden.contains(c.id())) continue;
            List<Enrollment> list = byCourse.get(c.id());
            Instant ends = list.stream().map(Enrollment::getEndsAt).filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(null);
            if (list.stream().anyMatch(e -> e.getEndsAt() == null)) ends = null;       // some enrolment without an end: indefinite access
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
     * Students with any enrolment in the course. Without looking at whether the enrolment is valid, suspended or expired: it only
     * leaves out whoever no longer has any (it was deleted).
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
    /** From strongest to weakest: with several enrolments, the first one they have wins. */
    private static final List<String> ENROLMENT_STATES = List.of(ENROLMENT_ACTIVE, ENROLMENT_SUSPENDED, ENROLMENT_EXPIRED);

    /**
     * Function: studentRoleCodes
     *
     * Codes of the course roles of the student archetype. If there are none, the student queries answer empty.
     */
    private List<String> studentRoleCodes() {
        return permissions.courseRoles().stream().filter(r -> "STUDENT".equals(r.archetype())).map(RoleView::code).toList();
    }

    // ================================================================== cohorts (synchronisation)
    // The cohort keeps working with its course closed (its period is informational): what is skipped is writing in THAT course, which
    // stays as a snapshot; the first sweep after the period is reopened (syncAllCohortMethods) applies what is pending.

    /** Enrols the missing members and removes those who left the cohort; it does not reactivate suspended enrolments. It does not touch a read-only course. */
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

    /** Suspends or deletes the enrolment depending on the method; returns whether it was deleted (then the caller readjusts the group). */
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

    // ================================================================== reconciliation (periodic task per institution)

    /**
     * Function: reconcile
     *
     * Periodic task per institution: grants or removes the roles when a date window starts or expires, and unenrols the expired ones
     * with expiry action {@code UNENROL}. Processes in rounds of 200 (up to 10 per phase). The queries exclude read-only courses
     * (in SQL, see {@code EnrollmentRepository}): their enrolments wait until the period is reopened.
     *
     * Returns:
     *
     *    How many enrolments it changed.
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
     * Safety net against lost events: sweeps all the institution's cohort methods and repairs the target groups of the courses that
     * have any method with a target (with a single read of methods; if none has one, no course is touched). Read-only courses are
     * skipped (done by {@link #syncCohortMethod} and {@code CourseGroupService.reconcileTargets}); when their period is reopened, the
     * next pass brings them up to date.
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
     * Makes the course role grant match the validity of the enrolment: if it stopped being valid (or the role changed) it revokes the
     * assignment; if it should be valid and is not, it grants it. Maintains the enrolment's {@code effective} flag.
     *
     * Parameters:
     *
     *    e            - Enrolment to synchronise.
     *    m            - Its method.
     *    courseNodeId - Course node in the context tree, where the roles are assigned.
     *    roleChanged  - Whether the enrolment's role has just changed (forces revoking the previous one).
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
     * Validity rule: the enrolment is active (not suspended), its method enabled and {@code now} falls within its window
     * ({@code startsAt} inclusive, {@code endsAt} exclusive).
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
     * Enrolling, editing an enrolment, unenrolling, importing (also the preview) and searching for whom to enrol: {@code enrol:manage}
     * and not being restricted to one's own groups. Someone who is would reach students of other groups with these writes, or would lift
     * the restriction by enrolling a second account as a teacher (the same reason as in {@code CourseGroupService.requireManage}).
     * Self-enrolment and the system paths (cohorts, memberships, reconciliation) do not go through here.
     */
    private void requireEnrolWrite(CourseView c) {
        require(Capabilities.ENROL_MANAGE, c);
        if (courseGroups.isRestricted(userId(), c)) throw new DomainException(ErrorCode.FORBIDDEN);
    }

    /**
     * Writing groups when enrolling, after {@link #requireEnrolWrite} (which already ruled out the restriction, resolved once per
     * request): only {@code group:manage} is missing. It is the guard of {@code CourseGroupService.requirePlacement} without resolving
     * the restriction again.
     */
    private void requirePlacement(CourseView c) {
        require(Capabilities.GROUP_MANAGE, c);
    }

    private static UUID userId() { return AuthenticatedPrincipal.current().userId(); }

    private static UUID actorOrNull() {
        return AuthenticatedPrincipal.find().filter(p -> p.kind() == AuthenticatedPrincipal.Kind.USER).map(AuthenticatedPrincipal::userId).orElse(null);
    }
}
