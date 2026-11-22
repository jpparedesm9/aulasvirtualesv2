package cloud.aulasvirtuales.lms.enrollment.internal;

import cloud.aulasvirtuales.lms.enrollment.CohortLookup;
import cloud.aulasvirtuales.lms.enrollment.GroupLookup;
import cloud.aulasvirtuales.lms.enrollment.Roster;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.Cohort;
import cloud.aulasvirtuales.lms.enrollment.internal.repo.CohortRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: RosterService
 *
 * Implementation of {@link Roster}: it delegates to the usual services ({@link CohortService}, {@link EnrollmentService},
 * {@link CourseGroupService}), so each write checks its permissions and rules as when done by hand. The lookups do not check
 * permissions: they only resolve references; whatever is done with them goes through the writes.
 */
@Service
@Transactional
class RosterService implements Roster {

    private final CohortRepository cohorts;
    private final CohortService cohortService;
    private final EnrollmentService enrollment;
    private final CourseGroupService groups;

    RosterService(CohortRepository cohorts, CohortService cohortService, EnrollmentService enrollment, CourseGroupService groups) {
        this.cohorts = cohorts;
        this.cohortService = cohortService;
        this.enrollment = enrollment;
        this.groups = groups;
    }

    @Override
    @Transactional(readOnly = true)
    public CohortLookup resolveCohort(String ref) {
        if (ref == null || ref.isBlank()) return CohortLookup.problem(CohortLookup.NOT_FOUND);
        String value = ref.trim();
        Optional<Cohort> byIdNumber = cohorts.findByIdNumber(value);
        if (byIdNumber.isPresent()) return CohortLookup.found(byIdNumber.get().getId());
        List<Cohort> byName = cohorts.findByName(value);
        if (byName.size() > 1) return CohortLookup.problem(CohortLookup.AMBIGUOUS);
        return byName.isEmpty() ? CohortLookup.problem(CohortLookup.NOT_FOUND) : CohortLookup.found(byName.get(0).getId());
    }

    @Override
    @Transactional(readOnly = true)
    public GroupLookup resolveGroup(UUID courseId, String ref) {
        if (ref == null || ref.isBlank()) return GroupLookup.notFound();
        return groups.lookup(courseId).find(ref).map(GroupLookup::found).orElseGet(GroupLookup::notFound);
    }

    @Override
    public void addToCohort(UUID cohortId, UUID userId) {
        cohortService.addMembers(cohortId, List.of(userId), null);
    }

    @Override
    public void enrol(UUID courseId, UUID userId, String courseRoleCode, UUID groupIdOrNull) {
        enrollment.enrolIfAbsent(courseId, userId, courseRoleCode, groupIdOrNull);
    }
}
