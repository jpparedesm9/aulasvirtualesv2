package cloud.aulasvirtuales.lms.catalog.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.PeriodRef;
import cloud.aulasvirtuales.lms.catalog.Periods;
import cloud.aulasvirtuales.lms.catalog.internal.domain.AcademicPeriod;
import cloud.aulasvirtuales.lms.catalog.internal.repo.AcademicPeriodRepository;
import cloud.aulasvirtuales.lms.catalog.internal.repo.CourseRepository;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: PeriodService
 *
 * Academic periods of the institution: create, edit, change status and delete. Implements {@link Periods} for the other modules.
 *
 * The period's status decides whether its courses are read-only: with the period CLOSED, {@code CatalogService} rejects the course
 * writes. Creating, editing, changing status and deleting require {@code period:manage}.
 */
@Service
@Transactional
public class PeriodService implements Periods {

    private final AcademicPeriodRepository periods;
    private final CourseRepository courses;
    private final Permissions permissions;

    public PeriodService(AcademicPeriodRepository periods, CourseRepository courses, Permissions permissions) {
        this.periods = periods;
        this.courses = courses;
        this.permissions = permissions;
    }

    /** All periods, from the most recent start to the oldest (undated last) and then by name. Requires {@code course:browse}. */
    @Transactional(readOnly = true)
    public List<AcademicPeriod> list() {
        if (!permissions.has(userId(), Capabilities.COURSE_BROWSE, permissions.systemNodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
        return periods.findAll().stream()
                .sorted(Comparator.comparing(AcademicPeriod::getStartsOn, Comparator.nullsLast(Comparator.<LocalDate>reverseOrder()))
                        .thenComparing(p -> p.getName().toLowerCase()))
                .toList();
    }

    /** Can the authenticated person manage periods? (decides whether they see the course count). */
    @Transactional(readOnly = true)
    public boolean canManage() { return permissions.has(userId(), Capabilities.PERIOD_MANAGE); }

    @Transactional(readOnly = true)
    public long courseCount(UUID periodId) { return courses.countByPeriodId(periodId); }

    /**
     * Function: create
     *
     * Creates a period in PLANNED status. Requires {@code period:manage}.
     *
     * Throws:
     *
     *    DomainException with {@code PERIOD_NAME_TAKEN} if the name already exists (case-insensitive) or {@code VALIDATION} if the end is
     *    before the start.
     */
    public AcademicPeriod create(String name, String code, LocalDate startsOn, LocalDate endsOn) {
        requireManage();
        String clean = name.trim();
        if (periods.existsByNameIgnoreCase(clean)) throw new DomainException(ErrorCode.PERIOD_NAME_TAKEN);
        validateDates(startsOn, endsOn);
        AcademicPeriod p = new AcademicPeriod(UUID.randomUUID(), clean);
        p.setCode(blankToNull(code));
        p.setDates(startsOn, endsOn);
        return periods.saveAndFlush(p);
    }

    /** Null fields = no change; {@code clearDates} clears both dates. */
    public AcademicPeriod update(UUID id, String name, String code, LocalDate startsOn, LocalDate endsOn, Boolean clearDates) {
        requireManage();
        AcademicPeriod p = get(id);
        if (name != null) {
            String clean = name.trim();
            if (clean.isEmpty()) throw new DomainException(ErrorCode.VALIDATION);
            if (!clean.equalsIgnoreCase(p.getName()) && periods.existsByNameIgnoreCase(clean)) throw new DomainException(ErrorCode.PERIOD_NAME_TAKEN);
            p.setName(clean);
        }
        if (code != null) p.setCode(blankToNull(code));
        LocalDate start = p.getStartsOn();
        LocalDate end = p.getEndsOn();
        if (Boolean.TRUE.equals(clearDates)) { start = null; end = null; }
        else {
            if (startsOn != null) start = startsOn;
            if (endsOn != null) end = endsOn;
        }
        validateDates(start, end);
        p.setDates(start, end);
        return periods.saveAndFlush(p);
    }

    /**
     * Function: changeStatus
     *
     * Changes the status (PLANNED, ACTIVE or CLOSED). Any transition among the three statuses is valid; closing the period makes its
     * courses read-only and reopening it opens them again.
     *
     * Throws:
     *
     *    DomainException with {@code VALIDATION} if the status does not exist.
     */
    public AcademicPeriod changeStatus(UUID id, String status) {
        requireManage();
        AcademicPeriod p = get(id);
        p.setStatus(parseStatus(status));
        return periods.saveAndFlush(p);
    }

    /**
     * Function: delete
     *
     * Deletes the period. Requires {@code period:manage}.
     *
     * Throws:
     *
     *    DomainException with {@code PERIOD_IN_USE} if any course uses it.
     */
    public void delete(UUID id) {
        requireManage();
        AcademicPeriod p = get(id);
        if (courses.countByPeriodId(id) > 0) throw new DomainException(ErrorCode.PERIOD_IN_USE);
        periods.delete(p);
        periods.flush();
    }

    // --- Public API (Periods): no permissions, the caller checks them ---

    @Override
    @Transactional(readOnly = true)
    public Optional<PeriodRef> find(UUID id) { return periods.findById(id).map(PeriodService::ref); }

    @Override
    @Transactional(readOnly = true)
    public PeriodRef require(UUID id) { return find(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND)); }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, String> names(Collection<UUID> ids) {
        if (ids.isEmpty()) return Map.of();
        return periods.findAllById(ids).stream().collect(Collectors.toMap(AcademicPeriod::getId, AcademicPeriod::getName));
    }

    private static PeriodRef ref(AcademicPeriod p) { return new PeriodRef(p.getId(), p.getName(), p.getStatus().name()); }

    private AcademicPeriod get(UUID id) { return periods.findById(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND)); }

    private void requireManage() {
        if (!permissions.has(userId(), Capabilities.PERIOD_MANAGE)) throw new DomainException(ErrorCode.FORBIDDEN);
    }

    private static UUID userId() { return AuthenticatedPrincipal.current().userId(); }

    private static AcademicPeriod.Status parseStatus(String status) {
        try {
            return AcademicPeriod.Status.valueOf(status);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new DomainException(ErrorCode.VALIDATION);
        }
    }

    private static void validateDates(LocalDate start, LocalDate end) {
        if (start != null && end != null && end.isBefore(start)) throw new DomainException(ErrorCode.VALIDATION);
    }

    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}
