package cloud.aulasvirtuales.lms.catalog.internal.web;

import cloud.aulasvirtuales.lms.catalog.internal.PeriodService;
import cloud.aulasvirtuales.lms.catalog.internal.domain.AcademicPeriod;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenant/periods")
public class PeriodController {

    public record PeriodDto(UUID id, String name, String code, LocalDate startsOn, LocalDate endsOn, String status, Long courseCount) { }
    public record PeriodBody(@NotBlank(message = "{validation.required}") @Size(max = 120) String name, @Size(max = 50) String code,
                             LocalDate startsOn, LocalDate endsOn) { }
    public record PatchPeriod(@Size(min = 1, max = 120) String name, @Size(max = 50) String code, LocalDate startsOn, LocalDate endsOn,
                              Boolean clearDates) { }
    public record StatusBody(@NotNull(message = "{validation.required}") String status) { }

    private final PeriodService periods;

    public PeriodController(PeriodService periods) { this.periods = periods; }

    private PeriodDto dto(AcademicPeriod p, boolean withCount) {
        return new PeriodDto(p.getId(), p.getName(), p.getCode(), p.getStartsOn(), p.getEndsOn(), p.getStatus().name(),
                withCount ? periods.courseCount(p.getId()) : null);
    }

    @GetMapping
    public List<PeriodDto> list() {
        List<AcademicPeriod> all = periods.list();
        boolean withCount = periods.canManage();
        return all.stream().map(p -> dto(p, withCount)).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public PeriodDto create(@Valid @RequestBody PeriodBody b) { return dto(periods.create(b.name(), b.code(), b.startsOn(), b.endsOn()), true); }

    @PatchMapping("/{id}")
    public PeriodDto patch(@PathVariable UUID id, @Valid @RequestBody PatchPeriod b) {
        return dto(periods.update(id, b.name(), b.code(), b.startsOn(), b.endsOn(), b.clearDates()), true);
    }

    @PutMapping("/{id}/status")
    public PeriodDto status(@PathVariable UUID id, @Valid @RequestBody StatusBody b) { return dto(periods.changeStatus(id, b.status()), true); }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id) { periods.delete(id); }
}
