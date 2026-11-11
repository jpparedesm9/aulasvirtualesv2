package cloud.aulasvirtuales.lms.enrollment.internal.web;

import cloud.aulasvirtuales.lms.enrollment.GroupRef;
import cloud.aulasvirtuales.lms.enrollment.internal.CourseGroupService;
import cloud.aulasvirtuales.lms.enrollment.internal.CourseGroupService.Counts;
import cloud.aulasvirtuales.lms.enrollment.internal.CourseGroupService.MemberResult;
import cloud.aulasvirtuales.lms.enrollment.internal.web.EnrollmentController.UserRef;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.CourseGroup;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenant/courses/{courseId}/groups")
public class CourseGroupController {

    /** {@code students} y {@code teachers}: personas con matrícula vigente en el paralelo, por rol. */
    public record GroupDto(UUID id, String name, String idNumber, String description, int students, int teachers) {
        static GroupDto of(CourseGroup g, Counts n) { return new GroupDto(g.getId(), g.getName(), g.getIdNumber(), g.getDescription(), n.students(), n.teachers()); }
    }
    public record GroupMemberDto(UserRef user, boolean teaching, String source) { }
    public record MembersBody(@NotEmpty @Size(max = 500) List<UUID> userIds) { }
    public record GroupBody(@NotBlank(message = "{validation.required}") @Size(max = 100) String name, @Size(max = 100) String idNumber,
                            @Size(max = 2000) String description) { }
    public record PatchGroup(@Size(min = 1, max = 100) String name, @Size(max = 100) String idNumber, @Size(max = 2000) String description) { }

    private final CourseGroupService groups;

    public CourseGroupController(CourseGroupService groups) { this.groups = groups; }

    @GetMapping
    public List<GroupDto> list(@PathVariable UUID courseId) {
        return groups.listWithCounts(courseId).stream().map(l -> GroupDto.of(l.group(), l.counts())).toList();
    }

    public record ModeBody(String mode) { }
    public record ModeDto(String mode) { }

    /** Cambia el modo de paralelos (NONE, VISIBLE o SEPARATE): lo decide quien gestiona paralelos y no está restringido. */
    @PutMapping("/mode")
    public ModeDto setMode(@PathVariable UUID courseId, @RequestBody ModeBody b) {
        return new ModeDto(groups.setMode(courseId, b.mode()));
    }

    public record GroupAccess(boolean canManage, boolean restricted) { }

    /** Lo que la pantalla de paralelos necesita saber de quien llama. */
    @GetMapping("/access")
    public GroupAccess access(@PathVariable UUID courseId) {
        CourseGroupService.Access a = groups.access(courseId);
        return new GroupAccess(a.canManage(), a.restricted());
    }

    /** Los paralelos de quien llama. */
    @GetMapping("/mine")
    public List<GroupRef> mine(@PathVariable UUID courseId) { return groups.mine(courseId); }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public GroupDto create(@PathVariable UUID courseId, @Valid @RequestBody GroupBody b) {
        return GroupDto.of(groups.create(courseId, b.name(), b.idNumber(), b.description()), Counts.ZERO);
    }

    @PatchMapping("/{groupId}")
    public GroupDto patch(@PathVariable UUID courseId, @PathVariable UUID groupId, @Valid @RequestBody PatchGroup b) {
        CourseGroup g = groups.update(courseId, groupId, b.name(), b.idNumber(), b.description());
        return groups.listWithCounts(courseId).stream().filter(l -> l.group().getId().equals(g.getId())).findFirst()
                .map(l -> GroupDto.of(l.group(), l.counts())).orElseThrow();
    }

    @DeleteMapping("/{groupId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID courseId, @PathVariable UUID groupId) { groups.delete(courseId, groupId); }

    @GetMapping("/{groupId}/members")
    public List<GroupMemberDto> members(@PathVariable UUID courseId, @PathVariable UUID groupId) {
        return groups.members(courseId, groupId).stream()
                .map(m -> new GroupMemberDto(UserRef.of(m.user()), m.teaching(), m.source().name())).toList();
    }

    @PostMapping("/{groupId}/members")
    public List<MemberResult> addMembers(@PathVariable UUID courseId, @PathVariable UUID groupId, @Valid @RequestBody MembersBody b) {
        return groups.addMembers(courseId, groupId, b.userIds());
    }

    @DeleteMapping("/{groupId}/members/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeMember(@PathVariable UUID courseId, @PathVariable UUID groupId, @PathVariable UUID userId) {
        groups.removeMember(courseId, groupId, userId);
    }
}
