package cloud.aulasvirtuales.lms.catalog.internal.web;

import cloud.aulasvirtuales.lms.catalog.internal.CatalogService;
import cloud.aulasvirtuales.lms.catalog.internal.domain.Course;
import cloud.aulasvirtuales.lms.catalog.internal.domain.CourseCategory;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.web.PageRequests;
import cloud.aulasvirtuales.lms.shared.web.PageResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/** Categories and courses. Authorization depends on each resource's node, so the service checks it. */
@RestController
@RequestMapping("/api/tenant")
public class CatalogController {

    public record CategoryDto(UUID id, UUID parentId, String name, String idNumber, String description, boolean visible, int sortOrder) {
        static CategoryDto of(CourseCategory c) {
            return new CategoryDto(c.getId(), c.getParentId(), c.getName(), c.getIdNumber(), c.getDescription(), c.isVisible(), c.getSortOrder());
        }
    }
    public record CreateCategory(UUID parentId, @NotBlank(message = "{validation.required}") @Size(max = 200) String name,
                                 @Size(max = 100) String idNumber, @Size(max = 5000) String description, Boolean visible, Integer sortOrder) { }
    public record PatchCategory(@Size(min = 1, max = 200) String name, @Size(max = 100) String idNumber, @Size(max = 5000) String description,
                                Boolean visible, Integer sortOrder) { }
    public record Move(UUID parentId) { }

    public record CourseDto(UUID id, UUID categoryId, String shortName, String fullName, String idNumber, String summary,
                            boolean visible, Instant startAt, Instant endAt, String groupMode, UUID periodId, boolean readOnly,
                            BigDecimal hours) {
        static CourseDto of(Course c, boolean readOnly) {
            return new CourseDto(c.getId(), c.getCategoryId(), c.getShortName(), c.getFullName(), c.getIdNumber(), c.getSummary(),
                    c.isVisible(), c.getStartAt(), c.getEndAt(), c.getGroupMode(), c.getPeriodId(), readOnly, c.getHours());
        }
    }
    public record CreateCourse(UUID categoryId, @NotBlank(message = "{validation.required}") @Size(max = 100) String shortName,
                               @NotBlank(message = "{validation.required}") @Size(max = 255) String fullName,
                               @Size(max = 100) String idNumber, @Size(max = 20000) String summary, Boolean visible,
                               Instant startAt, Instant endAt) { }
    public record PatchCourse(@Size(min = 1, max = 100) String shortName, @Size(min = 1, max = 255) String fullName,
                              @Size(max = 100) String idNumber, @Size(max = 20000) String summary, Boolean visible,
                              Instant startAt, Instant endAt, Boolean clearDates, UUID periodId, Boolean clearPeriod,
                              @DecimalMin(value = "0.5", message = "{error.course-hours.invalid}")
                              @DecimalMax(value = "9999", message = "{error.course-hours.invalid}") BigDecimal hours,
                              Boolean clearHours) { }
    public record MoveCourse(UUID categoryId) { }

    private final CatalogService catalog;
    private final Messages messages;

    public CatalogController(CatalogService catalog, Messages messages) {
        this.catalog = catalog;
        this.messages = messages;
    }

    // ---- categories

    @GetMapping("/categories")
    public List<CategoryDto> categories() {
        return catalog.listCategories().stream().map(CategoryDto::of).toList();
    }

    @PostMapping("/categories")
    @ResponseStatus(HttpStatus.CREATED)
    public CategoryDto createCategory(@Valid @RequestBody CreateCategory b) {
        return CategoryDto.of(catalog.createCategory(b.parentId(), b.name(), b.idNumber(), b.description(), b.visible(), b.sortOrder()));
    }

    @PatchMapping("/categories/{id}")
    public CategoryDto patchCategory(@PathVariable UUID id, @Valid @RequestBody PatchCategory b) {
        return CategoryDto.of(catalog.updateCategory(id, b.name(), b.idNumber(), b.description(), b.visible(), b.sortOrder(), null, false));
    }

    /** A null {@code parentId} = move to the root. */
    @PostMapping("/categories/{id}/move")
    public CategoryDto moveCategory(@PathVariable UUID id, @RequestBody Move b) {
        return CategoryDto.of(catalog.updateCategory(id, null, null, null, null, null, b.parentId(), b.parentId() == null));
    }

    @DeleteMapping("/categories/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteCategory(@PathVariable UUID id) { catalog.deleteCategory(id); }

    // ---- courses

    @GetMapping("/courses")
    public PageResponse<CourseDto> courses(@RequestParam(required = false) String query, @RequestParam(required = false) UUID categoryId,
                                           @RequestParam(defaultValue = "true") boolean includeSubcategories,
                                           @RequestParam(defaultValue = "false") boolean includeHidden,
                                           @RequestParam(required = false) String period,
                                           @RequestParam(required = false) String status,
                                           @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        Page<Course> found = catalog.searchCourses(query, categoryId, includeSubcategories, includeHidden, period, status,
                PageRequests.of(page, size, Sort.by("fullName", "id")));
        Set<UUID> readOnly = catalog.readOnlyOf(found.getContent());
        return PageResponse.of(found.map(c -> CourseDto.of(c, readOnly.contains(c.getId()))));
    }

    @PostMapping("/courses")
    @ResponseStatus(HttpStatus.CREATED)
    public CourseDto createCourse(@Valid @RequestBody CreateCourse b) {
        return dto(catalog.createCourse(b.categoryId(), b.shortName(), b.fullName(), b.idNumber(), b.summary(), b.visible(),
                b.startAt(), b.endAt()));
    }

    @GetMapping("/courses/{id}")
    public CourseDto course(@PathVariable UUID id) { return dto(catalog.visibleCourse(id)); }

    @GetMapping("/courses/{id}/access")
    public CatalogService.CourseAccess courseAccess(@PathVariable UUID id) { return catalog.accessOf(id); }

    @PatchMapping("/courses/{id}")
    public CourseDto patchCourse(@PathVariable UUID id, @Valid @RequestBody PatchCourse b) {
        boolean clear = Boolean.TRUE.equals(b.clearDates());
        boolean datesGiven = clear || b.startAt() != null || b.endAt() != null;
        boolean clearPeriod = Boolean.TRUE.equals(b.clearPeriod());
        boolean clearHours = Boolean.TRUE.equals(b.clearHours());
        requireHalfHours(b.hours());
        return dto(catalog.updateCourse(id, b.shortName(), b.fullName(), b.idNumber(), b.summary(), b.visible(),
                clear ? null : b.startAt(), clear ? null : b.endAt(), datesGiven, null, false,
                clearPeriod ? null : b.periodId(), clearPeriod, clearHours ? null : b.hours(), clearHours));
    }

    /** A null {@code categoryId} = no category (hangs from the root). */
    @PostMapping("/courses/{id}/move")
    public CourseDto moveCourse(@PathVariable UUID id, @RequestBody MoveCourse b) {
        return dto(catalog.updateCourse(id, null, null, null, null, null, null, null, false, b.categoryId(), b.categoryId() == null,
                null, false, null, false));
    }

    @DeleteMapping("/courses/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteCourse(@PathVariable UUID id) { catalog.deleteCourse(id); }

    /** Hours go in steps of one half: {@code 7.5} is accepted, {@code 7.3} is not (400). */
    private void requireHalfHours(BigDecimal hours) {
        if (hours != null && hours.multiply(BigDecimal.valueOf(2)).stripTrailingZeros().scale() > 0) {
            throw new DomainException(ErrorCode.VALIDATION)
                    .withProperty("errors", List.of(Map.of("field", "hours", "message", messages.get("error.course-hours.invalid"))));
        }
    }

    private CourseDto dto(Course c) { return CourseDto.of(c, catalog.isReadOnly(c)); }
}
