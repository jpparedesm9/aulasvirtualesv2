package cloud.aulasvirtuales.lms.enrollment.internal.web;

import cloud.aulasvirtuales.lms.enrollment.internal.CohortService;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.Cohort;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenant/cohorts")
public class CohortController {

    public record CohortDto(UUID id, String name, String idNumber, String description, long memberCount, UUID periodId) { }
    public record CohortBody(@NotBlank(message = "{validation.required}") @Size(max = 200) String name, @Size(max = 100) String idNumber,
                             @Size(max = 5000) String description, UUID periodId) { }
    /** {@code clearPeriod} distingue «quitar el periodo» de «no tocarlo»; si llegan ambos, gana {@code clearPeriod}. */
    public record PatchCohort(@Size(min = 1, max = 200) String name, @Size(max = 100) String idNumber, @Size(max = 5000) String description,
                              UUID periodId, Boolean clearPeriod) { }
    public record MemberDto(UUID userId, String displayName, String username, String email, Instant addedAt) { }
    public record AddMembers(@Size(max = 1000) List<UUID> userIds, @Size(max = 1000) List<String> logins) { }

    private final CohortService cohorts;

    public CohortController(CohortService cohorts) { this.cohorts = cohorts; }

    private CohortDto dto(Cohort c) { return new CohortDto(c.getId(), c.getName(), c.getIdNumber(), c.getDescription(), cohorts.memberCount(c.getId()), c.getPeriodId()); }

    @GetMapping
    public List<CohortDto> list() { return cohorts.list().stream().map(this::dto).toList(); }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CohortDto create(@Valid @RequestBody CohortBody b) { return dto(cohorts.create(b.name(), b.idNumber(), b.description(), b.periodId())); }

    @GetMapping("/{id}")
    public CohortDto get(@PathVariable UUID id) { return dto(cohorts.get(id)); }

    @PatchMapping("/{id}")
    public CohortDto patch(@PathVariable UUID id, @Valid @RequestBody PatchCohort b) { return dto(cohorts.update(id, b.name(), b.idNumber(), b.description(), b.periodId(), Boolean.TRUE.equals(b.clearPeriod()))); }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id) { cohorts.delete(id); }

    @GetMapping("/{id}/members")
    public List<MemberDto> members(@PathVariable UUID id) {
        return cohorts.members(id).stream().map(m -> new MemberDto(m.user().id(), m.user().displayName(), m.user().username(),
                m.user().email(), m.addedAt())).toList();
    }

    @PostMapping("/{id}/members")
    public CohortService.AddResult addMembers(@PathVariable UUID id, @Valid @RequestBody AddMembers b) {
        return cohorts.addMembers(id, b.userIds(), b.logins());
    }

    @DeleteMapping("/{id}/members/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeMember(@PathVariable UUID id, @PathVariable UUID userId) { cohorts.removeMember(id, userId); }
}
