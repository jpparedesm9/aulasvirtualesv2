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
 * Sections (groups) of a course: create, edit and delete them, and who belongs to each one.
 *
 * A student has at most one section per course; a teacher (any enrolment of theirs in the course with an EDITING_TEACHER or TEACHER
 * archetype role) accumulates as many as needed. Every membership has an origin: MANUAL (set by hand) or ENROL (dictated by the target
 * section of an enrolment method); the latter only goes away together with its method.
 *
 * About:
 *
 *    - Managing requires {@code group:manage}, not being restricted to one's own sections, and the course not being read-only
 *      ({@link #requireManage}).
 *    - Results of {@link #place}: {@link #ADDED}, {@link #MOVED}, {@link #ALREADY}, {@link #NOT_ENROLLED} and {@link #PROTECTED}.
 */
@Service
@Transactional
public class CourseGroupService {

    public static final String ADDED = "ADDED";
    public static final String MOVED = "MOVED";
    public static final String ALREADY = "ALREADY";
    public static final String NOT_ENROLLED = "NOT_ENROLLED";
    public static final String PROTECTED = "PROTECTED";

    /** A membership with the person and whether they act as a teacher (any enrolment of theirs in the course with a teaching role, in any state). */
    public record Member(UserAccount user, boolean teaching, CourseGroupMember.Source source) { }
    public record MemberResult(UUID userId, String outcome) { }
    /** People with a current enrolment in the section, by role. */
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

    /** A section with its counts. */
    public record Listed(CourseGroup group, Counts counts) { }

    /** Sections the caller sees, each with its counts (those outside a restricted caller's own neither show up nor are counted). */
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
        return all.stream().filter(g -> mine.contains(g.getId())).toList();      // the others are omitted, not zeroed out
    }

    /** Caller's sections. With a current enrolment or with {@code enrol:view}; otherwise 404 (the course does not exist for that person). */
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

    /** Deletes the section; its memberships cascade, enrolment methods that pointed to it are left without a section, and the course is reconciled. */
    public void delete(UUID courseId, UUID groupId) {
        CourseView c = courses.require(courseId);
        requireManage(c);
        c.requireWritable();
        groups.delete(find(courseId, groupId));
        groups.flush();
        reconcileTargets(courseId);      // whoever had this target moves to that of the next method with a target, if any
    }

    // ================================================================== membership

    /** People in the section. A single users query and a single enrolments query for the whole list. */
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

    /** Current students and teachers of each section of the course (suspended ones keep the row but do not count). */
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
     * Puts the people in the section. A student is moved from their previous section; a teacher accumulates. Requires permission to
     * manage sections and a writable course.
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
     * Like {@link #addMembers} without the guard: enrolment already applied it ({@link #requirePlacement}) before writing anything.
     *
     * Parameters:
     *
     *    courseId - Course.
     *    groupId  - Target section (must belong to the course).
     *    userIds  - People to place.
     *    userIds  - Personas a poner.
     *
     * Returns:
     *
     *    One result per person: ADDED, MOVED, ALREADY, NOT_ENROLLED or PROTECTED (a student with an ENROL membership in another section
     *    is not moved).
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
     * Removes a manually set membership; one that comes from an enrolment method only goes away with it ({@code GROUP_MEMBERSHIP_PROTECTED}).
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
     * Removes all of the person's memberships in the course (without the guard, like {@link #place}); 409 if any comes from a method.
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

    /** Whoever writes sections when enrolling needs the same as to add by hand: {@code group:manage} without restriction. */
    void requirePlacement(UUID courseId) { requireManage(courses.require(courseId)); }

    /**
     * Class: Lookup
     *
     * The course's sections, loaded once to resolve by {@code id_number} and, failing that, by case-insensitive name.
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
     * Tells whether placing this person in the section would collide. Same criterion as {@link #addOne}: a student with an ENROL membership
     * in another section is not moved. It is evaluated with the role their manual enrolment will have ({@code manualMethodId} with
     * {@code incomingRole}), to anticipate it without writing (preview, and row-by-row import).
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
     * Called by enrolment after deleting rows (and flushing them): whoever no longer has any enrolment in the course loses their memberships;
     * whoever keeps another one (for example manual and by cohort) keeps their section, unless that of a method with a target now changes
     * hands ({@link #reconcileTargets(UUID, Collection)}).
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

    // ================================================================== target section of the methods

    /** A method's target section must belong to the same course; otherwise 422. */
    void requireTarget(UUID courseId, UUID groupId) {
        if (groups.findByIdAndCourseId(groupId, courseId).isEmpty()) throw new DomainException(ErrorCode.VALIDATION);
    }

    void reconcileTargets(UUID courseId, UUID userId) { reconcileTargets(courseId, List.of(userId)); }

    /** Like {@link #reconcileTargets(UUID)}, only for those people: loads everything in bulk, no per-person queries. */
    void reconcileTargets(UUID courseId, Collection<UUID> userIds) {
        List<UUID> ids = userIds.stream().distinct().toList();
        if (!ids.isEmpty()) reconcile(courseId, ids);
    }

    /**
     * Function: reconcileTargets
     *
     * Leaves the ENROL membership of everyone in the course as {@link #reconcile} dictates. A read-only course is not touched: the periodic
     * repair skips it until its period is reopened (user writes that get here already answered 409 earlier).
     */
    void reconcileTargets(UUID courseId) {
        if (courses.isReadOnly(courseId)) return;
        reconcile(courseId, null);
    }

    /**
     * Function: reconcile
     *
     * The one rule of ENROL membership. Among the person's enrolments whose method has a target section, the method with the lowest
     * {@code sort_order} wins (on a tie, the oldest): the person ends up with a single ENROL membership, in that section and with that
     * method as origin.
     *
     * A student keeps no other membership (not even a MANUAL one); a teacher keeps the manual ones that do not clash with the method's.
     * If none of their enrolments has a target, no ENROL membership remains; and someone who is not a teacher and is left with several manual
     * memberships (was a teacher of several sections and no longer is) keeps only the oldest. A suspended enrolment counts: suspending
     * does not take anyone out of their section.
     *
     * Parameters:
     *
     *    courseId - Course to reconcile.
     *    userIds  - The people to reconcile, or {@code null} for everyone in the course.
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
        Map<UUID, List<CourseGroupMember>> manualOnly = new LinkedHashMap<>();      // no target: the manual ones they are left with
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
            members.flush();     // before inserting: the same (section, person) pair may be put back with another origin
        }
        if (!toAdd.isEmpty()) {
            members.saveAll(toAdd);
            members.flush();
        }
    }

    /**
     * Of those with several manual memberships and no method with a target, whoever is not a teacher (no enrolment with a teaching role,
     * in any state) keeps the oldest. A single enrolments query, only for those people.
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

    /** Those who have any of the given enrolments with a teaching role. */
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
     * Changes the course's section mode (NONE, VISIBLE or SEPARATE), with the same guard as the rest of the section writes.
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
     * Managing sections requires {@code group:manage} and not being restricted: someone who is restricted cannot lift their own restriction.
     */
    private void requireManage(CourseView c) {
        require(Capabilities.GROUP_MANAGE, c);
        if (queries.isRestricted(AuthenticatedPrincipal.current().userId(), c)) throw new DomainException(ErrorCode.FORBIDDEN);
    }

    /**
     * Class: Access
     *
     * Whether this person can manage sections in the course, and whether their view is limited to their own.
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
