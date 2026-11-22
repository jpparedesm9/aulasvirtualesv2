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
 * Catálogo de la institución: categorías (árbol), cursos y su visibilidad. Implementa {@link Courses} para los demás módulos.
 *
 * Cada categoría y cada curso tiene un nodo en el árbol de contextos de permisos ({@code permissions.createNode}); mover uno mueve su
 * nodo, y borrarlo borra el nodo y con él las asignaciones de rol. Los permisos se evalúan en el nodo del recurso (o en el del padre
 * al crear).
 *
 * About:
 *
 *    - Un curso con periodo cerrado es de solo lectura: las escrituras fallan con {@code COURSE_READ_ONLY} DESPUÉS de comprobar el
 *      permiso ({@link #requireWritable}).
 *    - Publica {@code CourseCreated}, {@code CourseVisibilityChanged} y {@code CourseDeleted} para que otros módulos reaccionen
 *      (matrículas por defecto, matrícula por membresía, limpieza de S3).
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

    // ------------------------------------------------------------------ categorías

    /**
     * Function: listCategories
     *
     * Categorías de la institución. Exige {@code course:browse}; quien no tiene {@code category:manage} no recibe las ocultas ni las que
     * cuelgan de una oculta.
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
     * Crea una categoría bajo otra o en la raíz. Exige {@code category:manage} en el nodo del padre (o en el de sistema para la raíz).
     *
     * Throws:
     *
     *    DomainException con {@code CONFLICT} si el {@code id_number} ya existe.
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
     * Edita una categoría; los campos nulos no cambian. Para moverla se da {@code newParentId} o {@code moveToRoot}: exige
     * {@code category:manage} también en el destino y mueve el nodo de permisos.
     *
     * Throws:
     *
     *    DomainException con {@code CONFLICT} si el {@code id_number} está en uso o la categoría se pone como su propio padre.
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
     * Borra la categoría y su nodo de permisos. Exige {@code category:manage}.
     *
     * Throws:
     *
     *    DomainException con {@code CONFLICT} si tiene subcategorías o cursos.
     */
    public void deleteCategory(UUID id) {
        CourseCategory c = category(id);
        requireCapability(userId(), Capabilities.CATEGORY_MANAGE, c.getNodeId());
        if (categories.existsByParentId(id) || courses.existsByCategoryId(id)) throw new DomainException(ErrorCode.CONFLICT);
        categories.delete(c);
        categories.flush();
        permissions.deleteNode(c.getNodeId());
    }

    // ------------------------------------------------------------------ cursos

    /**
     * Function: createCourse
     *
     * Crea un curso (en una categoría o en la raíz) con su nodo de permisos y publica {@code CourseCreated}. Exige {@code course:create}
     * en el nodo del padre.
     *
     * Throws:
     *
     *    DomainException con {@code CONFLICT} si el nombre corto (sin distinguir mayúsculas) o el {@code id_number} ya existen, también ante
     *    una carrera con otro alta del mismo código, o {@code VALIDATION} si el fin no es posterior al inicio.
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
            throw new DomainException(ErrorCode.CONFLICT);      // carrera con otro alta del mismo código
        }
        events.publishEvent(new CourseCreated(id));
        return c;
    }

    private static final Set<String> GROUP_MODES = Set.of("NONE", "VISIBLE", "SEPARATE");

    /**
     * Function: updateCourse
     *
     * Edita un curso. Campos nulos = sin cambio. {@code clearPeriod} quita el periodo (y gana sobre {@code periodId}); {@code clearHours}
     * quita las horas (y gana sobre {@code hours}); las fechas solo se tocan con {@code datesGiven}.
     *
     * Orden de comprobaciones: permiso {@code course:update} (403) y, si cambia de categoría, {@code course:create} en el destino; después
     * 409 {@code COURSE_READ_ONLY} si el periodo del curso está cerrado. Asignar un periodo cerrado es {@code PERIOD_CLOSED}. Si cambia la
     * visibilidad publica {@code CourseVisibilityChanged}.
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
        else if (hours != null) c.setHours(hours.setScale(1, java.math.RoundingMode.UNNECESSARY));   // como la columna: 40 -> 40.0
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
     * Cambia el modo de paralelos del curso. No comprueba permisos ni el solo-lectura: quien llama lo hace.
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
     * Borra el curso. Exige {@code course:delete} y que no sea de solo lectura. Publica {@code CourseDeleted} ANTES de borrar (el material
     * borra sus objetos de S3 y sus vídeos); matrículas, métodos y material caen por ON DELETE CASCADE y, con el nodo, las asignaciones de
     * rol del curso.
     */
    public void deleteCourse(UUID id) {
        Course c = course(id);
        requireCapability(userId(), Capabilities.COURSE_DELETE, c.getNodeId());
        requireWritable(c);
        events.publishEvent(new CourseDeleted(id));     // p. ej. el material borra sus objetos de S3 y sus vídeos
        courses.delete(c);          // matrículas, métodos y material caen por ON DELETE CASCADE
        courses.flush();
        permissions.deleteNode(c.getNodeId());     // y con el nodo, las asignaciones de rol del curso
    }

    /**
     * Class: CourseAccess
     *
     * Qué puede hacer el usuario actual sobre el curso ({@link #accessOf}). Las capabilities se evalúan en el nodo del curso.
     */
    public record CourseAccess(boolean canUpdate, boolean canDelete, boolean canViewEnrolments, boolean canManageEnrolments,
                               boolean canConfigureEnrolments, boolean canManageGroups, boolean readOnly, boolean canViewAsEditor,
                               boolean canIssueCertificates, boolean canGrade, boolean canViewAllGrades) { }

    /**
     * Function: accessOf
     *
     * Qué puede hacer el usuario actual sobre el curso (las capabilities se evalúan en el nodo del curso). Falla con 404 si el curso le
     * está oculto.
     *
     * En un curso de solo lectura las escrituras valen {@code false}; ver matrículas no cambia.
     *
     * About:
     *
     *    - {@code canViewAsEditor} - tiene {@code course:update} en el curso aunque el periodo esté cerrado; decide solo lecturas (ver el
     *      contenido y los borradores como editor sin estar matriculado), no concede ninguna escritura. Sin periodo cerrado coincide con
     *      {@code canUpdate}.
     *    - {@code canIssueCertificates} - {@code certificate:issue} en el curso; no depende del periodo (el visto bueno y la emisión siguen
     *      con el periodo cerrado, spec frente C §10).
     *    - {@code canGrade} ({@code assignment:grade}) y {@code canViewAllGrades} ({@code grades:viewall}) - abren la cuadrícula del libro,
     *      que es una lectura, así que tampoco bajan con el periodo (las celdas responden COURSE_READ_ONLY).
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
     * Indica si el periodo del curso está cerrado. Un curso sin periodo no hace ninguna consulta.
     */
    @Transactional(readOnly = true)
    public boolean isReadOnly(Course c) {
        if (c.getPeriodId() == null) return false;
        return periods.findById(c.getPeriodId()).map(p -> p.getStatus() == AcademicPeriod.Status.CLOSED).orElse(false);
    }

    /**
     * Function: readOnlyOf
     *
     * Ids de los cursos de solo lectura entre {@code list}: una sola consulta, y ninguna si ningún curso tiene periodo.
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
     * Curso visible para el usuario actual.
     *
     * Throws:
     *
     *    DomainException con {@code NOT_FOUND} si está oculto y no tiene {@code course:viewhidden} sobre él.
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
     * Búsqueda paginada de cursos. Exige {@code course:browse}; los ocultos solo salen si se pide {@code includeHidden} y se tiene
     * {@code course:viewhidden} (en la institución, no por curso).
     *
     * Parameters:
     *
     *    query                - Texto a buscar (se escapan {@code %}, {@code _} y {@code \}).
     *    categoryId           - Categoría a filtrar, o nulo para todas.
     *    includeSubcategories - Incluye el subárbol de {@code categoryId}.
     *    includeHidden        - Pide ver los ocultos.
     *    period               - Ausente o {@code current}: sin periodo más periodos activos; {@code all}: todos; {@code none}: sin periodo; o
     *                           el id de un periodo.
     *    pageable             - Paginación.
     *
     * Throws:
     *
     *    DomainException con {@code VALIDATION} si {@code period} no es ninguno de los valores anteriores ni un UUID.
     */
    @Transactional(readOnly = true)
    public Page<Course> searchCourses(String query, UUID categoryId, boolean includeSubcategories, boolean includeHidden,
                                      String period, Pageable pageable) {
        UUID me = userId();
        requireCapability(me, Capabilities.COURSE_BROWSE, permissions.systemNodeId());
        boolean seesHidden = includeHidden && permissions.has(me, Capabilities.COURSE_VIEW_HIDDEN);
        List<CourseCategory> all = categories.findAllByOrderBySortOrderAscNameAsc();
        Set<UUID> filter = categoryId == null ? Set.of() : includeSubcategories ? subtree(all, categoryId) : Set.of(categoryId);
        Set<UUID> hidden = seesHidden ? Set.of() : hiddenCategoryIds(all);
        String pattern = "%" + (query == null ? "" : query.trim().toLowerCase().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")) + "%";
        // period: ausente o «current» = sin periodo + periodos activos; «all» = todos; «none» = sin periodo; un id = ese periodo.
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
        return courses.search(pattern, categoryId != null, filter.isEmpty() ? Set.of(UUID.randomUUID()) : filter,
                !seesHidden, hidden.isEmpty() ? Set.of(UUID.randomUUID()) : hidden, false, Set.of(UUID.randomUUID()),
                filterPeriods, withoutPeriod, periodIds.isEmpty() ? Set.of(UUID.randomUUID()) : periodIds, pageable);
    }

    /**
     * Function: coursesByIds
     *
     * Cursos por id (p. ej. «mis cursos»). Devuelve los que existen tal cual: NO filtra los ocultos (quien llama usa
     * {@link #hiddenForAmong} o {@link #isHiddenFor}).
     */
    @Transactional(readOnly = true)
    public List<Course> coursesByIds(Collection<UUID> ids) {
        if (ids.isEmpty()) return List.of();
        return courses.findAllById(ids);
    }

    // ------------------------------------------------------------------ API para otros módulos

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

    /** Los cursos y las categorías se leen una vez; el permiso de ver ocultos solo se mira en los que lo están. */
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
     * Sin ningún periodo cerrado en la institución responde vacío tras una sola consulta a la tabla de periodos, sin cargar los cursos: lo
     * llaman vistas y repasos frecuentes (calendario, publicación programada, recordatorios).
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
     * Oculto para el usuario: no tiene {@code course:viewhidden} sobre el curso y el curso está oculto estructuralmente.
     */
    public boolean isHiddenFor(Course c, UUID userId) {
        if (permissions.has(userId, Capabilities.COURSE_VIEW_HIDDEN, c.getNodeId())) return false;
        return isStructurallyHidden(c);
    }

    /** Curso no visible o bajo una categoría oculta, sin mirar permisos. */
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
     * Categorías ocultas o con algún ancestro oculto (se sube por los padres con un tope de 64 niveles).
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

    /** Un curso: su periodo se busca por id (caché de primer nivel dentro de la transacción). */
    CourseView view(Course c) { return view(c, isReadOnly(c)); }

    /** Varios cursos: los periodos cerrados se resuelven con una sola consulta. */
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
