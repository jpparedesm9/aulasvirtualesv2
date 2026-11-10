package cloud.aulasvirtuales.lms.enrollment.internal.web;

import cloud.aulasvirtuales.lms.enrollment.internal.CourseGroupService;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.CourseGroup;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenant/courses/{courseId}/groups")
public class CourseGroupController {

    /** {@code students} y {@code teachers}: personas del paralelo por rol (de momento 0: los rellena la gestión de miembros). */
    public record GroupDto(UUID id, String name, String idNumber, String description, int students, int teachers) {
        static GroupDto of(CourseGroup g) { return new GroupDto(g.getId(), g.getName(), g.getIdNumber(), g.getDescription(), 0, 0); }
    }
    public record GroupBody(@NotBlank(message = "{validation.required}") @Size(max = 100) String name, @Size(max = 100) String idNumber,
                            @Size(max = 2000) String description) { }
    public record PatchGroup(@Size(min = 1, max = 100) String name, @Size(max = 100) String idNumber, @Size(max = 2000) String description) { }

    private final CourseGroupService groups;

    public CourseGroupController(CourseGroupService groups) { this.groups = groups; }

    @GetMapping
    public List<GroupDto> list(@PathVariable UUID courseId) { return groups.list(courseId).stream().map(GroupDto::of).toList(); }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public GroupDto create(@PathVariable UUID courseId, @Valid @RequestBody GroupBody b) {
        return GroupDto.of(groups.create(courseId, b.name(), b.idNumber(), b.description()));
    }

    @PatchMapping("/{groupId}")
    public GroupDto patch(@PathVariable UUID courseId, @PathVariable UUID groupId, @Valid @RequestBody PatchGroup b) {
        return GroupDto.of(groups.update(courseId, groupId, b.name(), b.idNumber(), b.description()));
    }

    @DeleteMapping("/{groupId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID courseId, @PathVariable UUID groupId) { groups.delete(courseId, groupId); }
}
