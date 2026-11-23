package cloud.aulasvirtuales.lms.catalog.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.access.ScopeLevels;
import cloud.aulasvirtuales.lms.catalog.CourseCreated;
import cloud.aulasvirtuales.lms.catalog.CourseDeleted;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.CourseVisibilityChanged;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.catalog.internal.domain.AcademicPeriod;
import cloud.aulasvirtuales.lms.catalog.internal.domain.Course;
import cloud.aulasvirtuales.lms.catalog.internal.domain.CourseCategory;
import cloud.aulasvirtuales.lms.catalog.internal.repo.AcademicPeriodRepository;
import cloud.aulasvirtuales.lms.catalog.internal.repo.CourseCategoryRepository;
import cloud.aulasvirtuales.lms.catalog.internal.repo.CourseRepository;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: CatalogService
 *
 * Institution catalogue: categories (tree), courses and their visibility. Implements {@link Courses} for the other modules.
 *
 * Every category and every course has a node in the permission context tree ({@code permissions.createNode}); moving one moves its
 * node, and deleting it deletes the node and, with it, the role assignments. Permissions are evaluated on the resource's node (or on
 * the parent's when creating).
 *
 * About:
 *
 *    - A course with a closed period is read-only: writes fail with {@code COURSE_READ_ONLY} AFTER the permission check
 *      ({@link #requireWritable}).
 *    - Publishes {@code CourseCreated}, {@code CourseVisibilityChanged} and {@code CourseDeleted} so other modules can react
 *      (default enrolments, membership enrolment, S3 cleanup).
 */
@Service
@Transactional
public class CatalogService implements Courses {

    private final CourseCategoryRepository categories;
    private final CourseRepository courses;
    private final AcademicPeriodRepository periods;
    private final Permissions permissions;
    private final ApplicationEventPublisher events;

    public CatalogService(CourseCategoryRepository categories, CourseRepository courses, AcademicPeriodRepository periods,
                          Permissions permissions, ApplicationEventPublisher events) {
        this.categories = categories;
        this.courses = courses;
        this.periods = periods;
        this.permissions = permissions;
        this.events = events;
    }

    // ------------------------------------------------------------------ categories

    /**
     * Function: listCategories
     *
     * Institution categories. Requires {@code course:browse}; whoever lacks {@code category:manage} does not receive the hidden ones nor
     * those hanging under a hidden one.
     */
    @Transactional(readOnly = true)
    public List<CourseCategory> listCategories() {
        UUID me = userId();
        requireCapability(me, Capabilities.COURSE_BROWSE, permissions.systemNodeId());
        List<CourseCategory> all = categories.findAllByOrderBySortOrderAscNameAsc();
        if (permissions.has(me, Capabilities.CATEGORY_MANAGE)) return all;
        Set<UUID> hidden = hiddenCategoryIds(all);
        return all.stream().filter(c -> !hidden.contains(c.getId())).toList();
    }

    /**
     * Function: createCategory
     *
     * Creates a category under another one or at the root. Requires {@code category:manage} on the parent's node (or on the system node for the root).
     *
     * Throws:
     *
     *    DomainException with {@code CONFLICT} if the {@code id_number} already exists.
     */
    public CourseCategory createCategory(UUID parentId, String name, String idNumber, String description, Boolean visible, Integer sortOrder) {
        UUID me = userId();
        CourseCategory parent = parentId == null ? null : category(parentId);
        long parentNode = parent == null ? permissions.systemNodeId() : parent.getNodeId();
        requireCapability(me, Capabilities.CATEGORY_MANAGE, parentNode);
        String number = blankToNull(idNumber);
        if (number != null && categories.existsByIdNumber(number)) throw new DomainException(ErrorCode.CONFLICT);
        UUID id = UUID.randomUUID();
        long node = permissions.createNode(ScopeLevels.CATEGORY, id, parentNode);
        CourseCategory c = new CourseCategory(id, parentId, node, name.trim());
        c.setIdNumber(number);
        if (description != null) c.setDescription(description);
        if (visible != null) c.setVisible(visible);
        if (sortOrder != null) c.setSortOrder(sortOrder);
        return categories.saveAndFlush(c);
    }

    /**
     * Function: updateCategory
     *
     * Edits a category; null fields do not change. To move it, give {@code newParentId} or {@code moveToRoot}: it requires
     * {@code category:manage} on the destination too and moves the permission node.
     *
     * Throws:
     *
     *    DomainException with {@code CONFLICT} if the {@code id_number} is in use or the category is set as its own parent.
     */
    public CourseCategory updateCategory(UUID id, String name, String idNumber, String description, Boolean visible,
                                         Integer sortOrder, UUID newParentId, boolean moveToRoot) {
        UUID me = userId();
        CourseCategory c = category(id);
        requireCapability(me, Capabilities.CATEGORY_MANAGE, c.getNodeId());
        if (name != null) c.setName(name.trim());
        if (idNumber != null) {
            String number = blankToNull(idNumber);
            if (number != null && !number.equals(c.getIdNumber()) && categories.existsByIdNumber(number)) {
                throw new DomainException(ErrorCode.CONFLICT);
            }
            c.setIdNumber(number);
        }
        if (description != null) c.setDescription(description);
        if (visible != null) c.setVisible(visible);
        if (sortOrder != null) c.setSortOrder(sortOrder);
        if (newParentId != null || moveToRoot) {
            if (newParentId != null && newParentId.equals(id)) throw new DomainException(ErrorCode.CONFLICT);
            long parentNode = newParentId == null ? permissions.systemNodeId() : category(newParentId).getNodeId();
            requireCapability(me, Capabilities.CATEGORY_MANAGE, parentNode);
            permissions.moveNode(c.getNodeId(), parentNode);
            c.setParentId(newParentId);
        }
        return categories.saveAndFlush(c);
    }

    /**
     * Function: deleteCategory
     *
     * Deletes the category and its permission node. Requires {@code category:manage}.
     *
     * Throws:
     *
     *    DomainException with {@code CONFLICT} if it has subcategories or courses.
     */
    public void deleteCategory(UUID id) {
        CourseCategory c = category(id);
        requireCapability(userId(), Capabilities.CATEGORY_MANAGE, c.getNodeId());
        if (categories.existsByParentId(id) || courses.existsByCategoryId(id)) throw new DomainException(ErrorCode.CONFLICT);
        categories.delete(c);
        categories.flush();
        permissions.deleteNode(c.getNodeId());
    }

    // ------------------------------------------------------------------ courses

    /**
     * Function: createCourse
     *
     * Creates a course (in a category or at the root) with its permission node and publishes {@code CourseCreated}. Requires
     * {@code course:create} on the parent's node.
     *
     * Throws:
     *
     *    DomainException with {@code CONFLICT} if the short name (case-insensitive) or the {@code id_number} already exist, also on
     *    a race with another creation of the same code, or {@code VALIDATION} if the end is not after the start.
     */
    public Course createCourse(UUID categoryId, String shortName, String fullName, String idNumber, String summary,
                               Boolean visible, Instant startAt, Instant endAt) {
        UUID me = userId();
        CourseCategory category = categoryId == null ? null : category(categoryId);
        long parentNode = category == null ? permissions.systemNodeId() : category.getNodeId();
        requireCapability(me, Capabilities.COURSE_CREATE, parentNode);
        validateDates(startAt, endAt);
        String code = shortName.trim();
        String number = blankToNull(idNumber);
        if (courses.existsByShortNameIgnoreCase(code) || (number != null && courses.existsByIdNumber(number))) {
            throw new DomainException(ErrorCode.CONFLICT);
        }
        UUID id = UUID.randomUUID();
        long node = permissions.createNode(ScopeLevels.COURSE, id, parentNode);
        Course c = new Course(id, categoryId, node, code, fullName.trim());
        c.setIdNumber(number);
        if (summary != null) c.setSummary(summary);
        if (visible != null) c.setVisible(visible);
        c.setDates(startAt, endAt);
        try {
            courses.saveAndFlush(c);
        } catch (DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.CONFLICT);      // race with another creation of the same code
        }
        events.publishEvent(new CourseCreated(id));
        return c;
    }

    private static final Set<String> GROUP_MODES = Set.of("NONE", "VISIBLE", "SEPARATE");

    /**
     * Function: updateCourse
     *
     * Edits a course. Null fields = no change. {@code clearPeriod} removes the period (and wins over {@code periodId}); {@code clearHours}
     * removes the hours (and wins over {@code hours}); the dates are only touched with {@code datesGiven}.
     *
     * Order of checks: {@code course:update} permission (403) and, if the category changes, {@code course:create} on the destination; then
     * 409 {@code COURSE_READ_ONLY} if the course's period is closed. Assigning a closed period is {@code PERIOD_CLOSED}. If the
     * visibility changes it publishes {@code CourseVisibilityChanged}.
     */
    public Course updateCourse(UUID id, String shortName, String fullName, String idNumber, String summary, Boolean visible,
                               Instant startAt, Instant endAt, boolean datesGiven, UUID newCategoryId, boolean moveToRoot,
                               UUID periodId, boolean clearPeriod, BigDecimal hours, boolean clearHours) {
        UUID me = userId();
        Course c = course(id);
        boolean wasVisible = c.isVisible();
        requireCapability(me, Capabilities.COURSE_UPDATE, c.getNodeId());
        boolean move = newCategoryId != null || moveToRoot;
        long parentNode = 0;
        if (move) {
            parentNode = newCategoryId == null ? permissions.systemNodeId() : category(newCategoryId).getNodeId();
            requireCapability(me, Capabilities.COURSE_CREATE, parentNode);
        }
        requireWritable(c);
        if (shortName != null && !shortName.trim().equalsIgnoreCase(c.getShortName())) {
            if (courses.existsByShortNameIgnoreCase(shortName.trim())) throw new DomainException(ErrorCode.CONFLICT);
        }
        if (shortName != null) c.setShortName(shortName.trim());
        if (fullName != null) c.setFullName(fullName.trim());
        if (idNumber != null) {
            String number = blankToNull(idNumber);
            if (number != null && !number.equals(c.getIdNumber()) && courses.existsByIdNumber(number)) {
                throw new DomainException(ErrorCode.CONFLICT);
            }
            c.setIdNumber(number);
        }
        if (summary != null) c.setSummary(summary);
        if (visible != null) c.setVisible(visible);
        if (datesGiven) {
            validateDates(startAt, endAt);
            c.setDates(startAt, endAt);
        }
        if (move) {
            permissions.moveNode(c.getNodeId(), parentNode);
            c.setCategoryId(newCategoryId);
        }
        if (clearHours) c.setHours(null);
        else if (hours != null) c.setHours(hours.setScale(1, java.math.RoundingMode.UNNECESSARY));   // like the column: 40 -> 40.0
        if (clearPeriod) {
            if (c.getPeriodId() != null) c.setPeriodId(null);
        } else if (periodId != null && !periodId.equals(c.getPeriodId())) {
            AcademicPeriod p = periods.findById(periodId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            if (p.getStatus() == AcademicPeriod.Status.CLOSED) throw new DomainException(ErrorCode.PERIOD_CLOSED);
            c.setPeriodId(periodId);
        }
        Course saved;
        try {
            saved = courses.saveAndFlush(c);
        } catch (DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.CONFLICT);
        }
        if (saved.isVisible() != wasVisible) events.publishEvent(new CourseVisibilityChanged(id, saved.isVisible()));
        return saved;
    }

    /**
     * Function: setGroupMode
     *
     * Changes the course's parallel-group mode. It checks neither permissions nor read-only: the caller does.
     */
    @Override
    public void setGroupMode(UUID courseId, String groupMode) {
        if (groupMode == null || !GROUP_MODES.contains(groupMode)) throw new DomainException(ErrorCode.VALIDATION);
        Course c = course(courseId);
        c.setGroupMode(groupMode);
        courses.saveAndFlush(c);
    }

    /**
     * Function: deleteCourse
     *
     * Deletes the course. Requires {@code course:delete} and that it is not read-only. Publishes {@code CourseDeleted} BEFORE deleting
     * (the material module deletes its S3 objects and its videos); enrolments, methods and material fall away through ON DELETE CASCADE
     * and, with the node, the course's role assignments.
     */
    public void deleteCourse(UUID id) {
        Course c = course(id);
        requireCapability(userId(), Capabilities.COURSE_DELETE, c.getNodeId());
        requireWritable(c);
        events.publishEvent(new CourseDeleted(id));     // e.g. the material module deletes its S3 objects and its videos
        courses.delete(c);          // enrolments, methods and material fall away through ON DELETE CASCADE
        courses.flush();
        permissions.deleteNode(c.getNodeId());     // and with the node, the course's role assignments
    }

    /**
     * Class: CourseAccess
     *
     * What the current user can do on the course ({@link #accessOf}). Capabilities are evaluated on the course's node.
     */
    public record CourseAccess(boolean canUpdate, boolean canDelete, boolean canViewEnrolments, boolean canManageEnrolments,
                               boolean canConfigureEnrolments, boolean canManageGroups, boolean readOnly, boolean canViewAsEditor,
                               boolean canIssueCertificates, boolean canGrade, boolean canViewAllGrades) { }

    /**
     * Function: accessOf
     *
     * What the current user can do on the course (capabilities are evaluated on the course's node). Fails with 404 if the course is
     * hidden from them.
     *
     * In a read-only course the writes are {@code false}; viewing enrolments does not change.
     *
     * About:
     *
     *    - {@code canViewAsEditor} - has {@code course:update} on the course even if the period is closed; it only decides reads (viewing
     *      the content and the drafts as an editor without being enrolled), it grants no write. Without a closed period it matches
     *      {@code canUpdate}.
     *    - {@code canIssueCertificates} - {@code certificate:issue} on the course; it does not depend on the period (approval and issuance
     *      continue with the period closed, spec front C §10).
     *    - {@code canGrade} ({@code assignment:grade}) and {@code canViewAllGrades} ({@code grades:viewall}) - open the gradebook grid,
     *      which is a read, so they do not drop with the period either (the cells answer COURSE_READ_ONLY).
     */
    @Transactional(readOnly = true)
    public CourseAccess accessOf(UUID id) {
        Course c = visibleCourse(id);
        UUID me = userId();
        long n = c.getNodeId();
        boolean ro = isReadOnly(c);
        boolean writable = !ro;
        boolean editor = permissions.has(me, Capabilities.COURSE_UPDATE, n);
        return new CourseAccess(writable && editor,
                writable && permissions.has(me, Capabilities.COURSE_DELETE, n),
                permissions.has(me, Capabilities.ENROL_VIEW, n), writable && permissions.has(me, Capabilities.ENROL_MANAGE, n),
                writable && permissions.has(me, Capabilities.ENROL_CONFIG, n), writable && permissions.has(me, Capabilities.GROUP_MANAGE, n),
                ro, editor, permissions.has(me, Capabilities.CERTIFICATE_ISSUE, n),
                permissions.has(me, Capabilities.ASSIGNMENT_GRADE, n), permissions.has(me, Capabilities.GRADES_VIEWALL, n));
    }

    /**
     * Function: isReadOnly
     *
     * Tells whether the course's period is closed. A course without a period makes no query.
     */
    @Transactional(readOnly = true)
    public boolean isReadOnly(Course c) {
        if (c.getPeriodId() == null) return false;
        return periods.findById(c.getPeriodId()).map(p -> p.getStatus() == AcademicPeriod.Status.CLOSED).orElse(false);
    }

    /**
     * Function: readOnlyOf
     *
     * Ids of the read-only courses among {@code list}: a single query, and none if no course has a period.
     */
    @Transactional(readOnly = true)
    public Set<UUID> readOnlyOf(Collection<Course> list) {
        if (list.stream().allMatch(c -> c.getPeriodId() == null)) return Set.of();
        Set<UUID> closed = periods.findIdsByStatus(AcademicPeriod.Status.CLOSED);
        return list.stream().filter(c -> c.getPeriodId() != null && closed.contains(c.getPeriodId()))
                .map(Course::getId).collect(Collectors.toSet());
    }

    /**
     * Function: visibleCourse
     *
     * Course visible to the current user.
     *
     * Throws:
     *
     *    DomainException with {@code NOT_FOUND} if it is hidden and the user lacks {@code course:viewhidden} on it.
     */
    @Transactional(readOnly = true)
    public Course visibleCourse(UUID id) {
        Course c = course(id);
        UUID me = userId();
        if (isHiddenFor(c, me)) throw new DomainException(ErrorCode.NOT_FOUND);
        return c;
    }

    /**
     * Function: searchCourses
     *
     * Paginated course search. Requires {@code course:browse}; hidden ones only come out if {@code includeHidden} is requested and the user has
     * {@code course:viewhidden} (on the institution, not per course).
     *
     * Parameters:
     *
     *    query                - Text to search (escapes {@code %}, {@code _} and {@code \}).
     *    categoryId           - Category to filter by, or null for all.
     *    includeSubcategories - Include the subtree of {@code categoryId}.
     *    includeHidden        - Ask to see the hidden ones.
     *    period               - Absent or {@code current}: no period plus active periods; {@code all}: all; {@code none}: no period; or
     *                           the id of a period.
     *    status               - Absent or {@code all}: no filter; {@code visible}: visible courses; {@code hidden}: hidden courses;
     *                           {@code readonly}: courses whose period is CLOSED (a course without a period is never read-only).
     *    pageable             - Pagination.
     *
     * Throws:
     *
     *    DomainException with {@code VALIDATION} if {@code period} is none of the values above nor a UUID, or if {@code status} is
     *    none of the values above.
     */
    @Transactional(readOnly = true)
    public Page<Course> searchCourses(String query, UUID categoryId, boolean includeSubcategories, boolean includeHidden,
                                      String period, String status, Pageable pageable) {
        UUID me = userId();
        requireCapability(me, Capabilities.COURSE_BROWSE, permissions.systemNodeId());
        boolean seesHidden = includeHidden && permissions.has(me, Capabilities.COURSE_VIEW_HIDDEN);
        List<CourseCategory> all = categories.findAllByOrderBySortOrderAscNameAsc();
        Set<UUID> filter = categoryId == null ? Set.of() : includeSubcategories ? subtree(all, categoryId) : Set.of(categoryId);
        Set<UUID> hidden = seesHidden ? Set.of() : hiddenCategoryIds(all);
        String pattern = "%" + (query == null ? "" : query.trim().toLowerCase().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")) + "%";
        // period: absent or «current» = no period + active periods; «all» = all; «none» = no period; an id = that period.
        String mode = period == null ? "current" : period;
        boolean filterPeriods = !mode.equals("all");
        boolean withoutPeriod = mode.equals("current") || mode.equals("none");
        Set<UUID> periodIds = switch (mode) {
            case "all", "none" -> Set.of();
            case "current" -> periods.findIdsByStatus(AcademicPeriod.Status.ACTIVE);
            default -> {
                UUID id;
                try { id = UUID.fromString(mode); } catch (IllegalArgumentException e) { throw new DomainException(ErrorCode.VALIDATION); }
                yield Set.of(id);
            }
        };
        // status: absent or «all» = no filter; «visible» / «hidden» = by course visibility; «readonly» = period in CLOSED state.
        String statusMode = status == null ? "all" : status;
        if (!Set.of("all", "visible", "hidden", "readonly").contains(statusMode)) throw new DomainException(ErrorCode.VALIDATION);
        boolean onlyClosed = statusMode.equals("readonly");
        Set<UUID> closedIds = onlyClosed ? periods.findIdsByStatus(AcademicPeriod.Status.CLOSED) : Set.of();
        return courses.search(pattern, categoryId != null, filter.isEmpty() ? Set.of(UUID.randomUUID()) : filter,
                !seesHidden, hidden.isEmpty() ? Set.of(UUID.randomUUID()) : hidden, false, Set.of(UUID.randomUUID()),
                filterPeriods, withoutPeriod, periodIds.isEmpty() ? Set.of(UUID.randomUUID()) : periodIds,
                statusMode.equals("hidden"), statusMode.equals("visible"), onlyClosed,
                closedIds.isEmpty() ? Set.of(UUID.randomUUID()) : closedIds, pageable);
    }

    /**
     * Function: coursesByIds
     *
     * Courses by id (e.g. «my courses»). Returns those that exist as they are: it does NOT filter the hidden ones (the caller uses
     * {@link #hiddenForAmong} or {@link #isHiddenFor}).
     */
    @Transactional(readOnly = true)
    public List<Course> coursesByIds(Collection<UUID> ids) {
        if (ids.isEmpty()) return List.of();
        return courses.findAllById(ids);
    }

    // ------------------------------------------------------------------ API for other modules

    @Override
    @Transactional(readOnly = true)
    public Optional<CourseView> find(UUID courseId) {
        return courses.findById(courseId).map(this::view);
    }

    @Override
    @Transactional(readOnly = true)
    public CourseView require(UUID courseId) {
        return find(courseId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<CourseView> findByRef(String ref) {
        if (ref == null || ref.isBlank()) return Optional.empty();
        String value = ref.trim();
        return courses.findByIdNumber(value).or(() -> courses.findByShortNameIgnoringCase(value)).map(this::view);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isHiddenFor(UUID courseId, UUID userId) {
        return isHiddenFor(course(courseId), userId);
    }

    /** Courses and categories are read once; the view-hidden permission is only checked on those that are hidden. */
    @Override
    @Transactional(readOnly = true)
    public Set<UUID> hiddenForAmong(Collection<UUID> courseIds, UUID userId) {
        if (courseIds.isEmpty()) return Set.of();
        List<Course> list = coursesByIds(courseIds);
        Set<UUID> hiddenCategories = list.stream().anyMatch(c -> c.isVisible() && c.getCategoryId() != null)
                ? hiddenCategoryIds(categories.findAllByOrderBySortOrderAscNameAsc()) : Set.of();
        Set<UUID> out = new HashSet<>();
        for (Course c : list) {
            boolean structurally = !c.isVisible() || (c.getCategoryId() != null && hiddenCategories.contains(c.getCategoryId()));
            if (structurally && !permissions.has(userId, Capabilities.COURSE_VIEW_HIDDEN, c.getNodeId())) out.add(c.getId());
        }
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isHidden(UUID courseId) {
        return courses.findById(courseId).map(this::isStructurallyHidden).orElse(false);
    }

    @Override
    @Transactional(readOnly = true)
    public List<CourseView> findAll(Collection<UUID> courseIds) {
        return views(coursesByIds(courseIds));
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> idsOfPeriod(UUID periodId) {
        return courses.findIdsByPeriodId(periodId);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isReadOnly(UUID courseId) {
        return courses.findById(courseId).map(this::isReadOnly).orElse(false);
    }

    /**
     * With no closed period in the institution it answers empty after a single query to the periods table, without loading the courses: it is
     * called by frequent views and sweeps (calendar, scheduled publishing, reminders).
     */
    @Override
    @Transactional(readOnly = true)
    public Set<UUID> readOnlyAmong(Collection<UUID> courseIds) {
        if (courseIds.isEmpty()) return Set.of();
        Set<UUID> closed = periods.findIdsByStatus(AcademicPeriod.Status.CLOSED);
        if (closed.isEmpty()) return Set.of();
        return coursesByIds(courseIds).stream().filter(c -> c.getPeriodId() != null && closed.contains(c.getPeriodId()))
                .map(Course::getId).collect(Collectors.toSet());
    }

    @Override
    @Transactional(readOnly = true)
    public List<CourseView> visibleCourses() {
        Set<UUID> hidden = hiddenCategoryIds(categories.findAllByOrderBySortOrderAscNameAsc());
        return views(courses.findByVisibleTrueOrderByFullNameAsc().stream()
                .filter(c -> c.getCategoryId() == null || !hidden.contains(c.getCategoryId())).toList());
    }

    // ------------------------------------------------------------------ helpers

    /**
     * Function: isHiddenFor
     *
     * Hidden for the user: lacks {@code course:viewhidden} on the course and the course is structurally hidden.
     */
    public boolean isHiddenFor(Course c, UUID userId) {
        if (permissions.has(userId, Capabilities.COURSE_VIEW_HIDDEN, c.getNodeId())) return false;
        return isStructurallyHidden(c);
    }

    /** Course that is not visible or sits under a hidden category, without looking at permissions. */
    private boolean isStructurallyHidden(Course c) {
        if (!c.isVisible()) return true;
        if (c.getCategoryId() == null) return false;
        return hiddenCategoryIds(categories.findAllByOrderBySortOrderAscNameAsc()).contains(c.getCategoryId());
    }

    private static Set<UUID> subtree(List<CourseCategory> all, UUID rootId) {
        Map<UUID, List<UUID>> children = new HashMap<>();
        for (CourseCategory c : all) if (c.getParentId() != null) children.computeIfAbsent(c.getParentId(), k -> new ArrayList<>()).add(c.getId());
        Set<UUID> out = new HashSet<>();
        Deque<UUID> stack = new ArrayDeque<>(List.of(rootId));
        while (!stack.isEmpty()) {
            UUID id = stack.pop();
            if (out.add(id)) stack.addAll(children.getOrDefault(id, List.of()));
        }
        return out;
    }

    /**
     * Function: hiddenCategoryIds
     *
     * Categories that are hidden or have a hidden ancestor (it climbs through the parents with a cap of 64 levels).
     */
    private static Set<UUID> hiddenCategoryIds(List<CourseCategory> all) {
        Map<UUID, CourseCategory> byId = all.stream().collect(Collectors.toMap(CourseCategory::getId, Function.identity()));
        Set<UUID> hidden = new HashSet<>();
        for (CourseCategory c : all) {
            UUID cursor = c.getId();
            int guard = 0;
            while (cursor != null && guard++ < 64) {
                CourseCategory cur = byId.get(cursor);
                if (cur == null) break;
                if (!cur.isVisible()) { hidden.add(c.getId()); break; }
                cursor = cur.getParentId();
            }
        }
        return hidden;
    }

    private CourseCategory category(UUID id) {
        return categories.findById(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    private Course course(UUID id) {
        return courses.findById(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    private void requireCapability(UUID userId, String capability, long nodeId) {
        if (!permissions.has(userId, capability, nodeId)) throw new DomainException(ErrorCode.FORBIDDEN);
    }

    private static UUID userId() { return AuthenticatedPrincipal.current().userId(); }

    private static void validateDates(Instant startAt, Instant endAt) {
        if (startAt != null && endAt != null && !endAt.isAfter(startAt)) throw new DomainException(ErrorCode.VALIDATION);
    }

    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }

    private void requireWritable(Course c) {
        if (isReadOnly(c)) throw new DomainException(ErrorCode.COURSE_READ_ONLY);
    }

    /** One course: its period is looked up by id (first-level cache within the transaction). */
    CourseView view(Course c) { return view(c, isReadOnly(c)); }

    /** Several courses: closed periods are resolved with a single query. */
    private List<CourseView> views(List<Course> list) {
        Set<UUID> readOnly = readOnlyOf(list);
        return list.stream().map(c -> view(c, readOnly.contains(c.getId()))).toList();
    }

    private static CourseView view(Course c, boolean readOnly) {
        return new CourseView(c.getId(), c.getCategoryId(), c.getNodeId(), c.getShortName(), c.getFullName(), c.getIdNumber(),
                c.getSummary(), c.isVisible(), c.getStartAt(), c.getEndAt(), c.getGroupMode(), c.getPeriodId(), readOnly,
                c.getHours());
    }
}
