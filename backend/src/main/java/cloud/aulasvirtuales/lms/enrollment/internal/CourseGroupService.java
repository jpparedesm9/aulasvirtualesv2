package cloud.aulasvirtuales.lms.enrollment.internal;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.catalog.CourseView;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.enrollment.internal.domain.CourseGroup;
import cloud.aulasvirtuales.lms.enrollment.internal.repo.CourseGroupRepository;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Paralelos de un curso: alta, edición y baja. La pertenencia de las personas se gestiona aparte. */
@Service
@Transactional
public class CourseGroupService {

    private final CourseGroupRepository groups;
    private final Courses courses;
    private final Permissions permissions;

    public CourseGroupService(CourseGroupRepository groups, Courses courses, Permissions permissions) {
        this.groups = groups;
        this.courses = courses;
        this.permissions = permissions;
    }

    @Transactional(readOnly = true)
    public List<CourseGroup> list(UUID courseId) {
        CourseView c = courses.require(courseId);
        require(Capabilities.ENROL_VIEW, c);
        return groups.findByCourseIdOrderBySortOrderAscNameAsc(courseId);
    }

    public CourseGroup create(UUID courseId, String name, String idNumber, String description) {
        CourseView c = courses.require(courseId);
        require(Capabilities.GROUP_MANAGE, c);
        String number = blankToNull(idNumber);
        checkName(courseId, name.trim(), null);
        checkIdNumber(courseId, number, null);
        return groups.saveAndFlush(new CourseGroup(courseId, name.trim(), number, description));
    }

    public CourseGroup update(UUID courseId, UUID groupId, String name, String idNumber, String description) {
        CourseView c = courses.require(courseId);
        require(Capabilities.GROUP_MANAGE, c);
        CourseGroup g = find(courseId, groupId);
        if (name != null) {
            checkName(courseId, name.trim(), g.getId());
            g.setName(name.trim());
        }
        if (idNumber != null) {
            String number = blankToNull(idNumber);
            checkIdNumber(courseId, number, g.getId());
            g.setIdNumber(number);
        }
        if (description != null) g.setDescription(description);
        return groups.saveAndFlush(g);
    }

    /** Borra el paralelo; sus pertenencias caen en cascada y los métodos de matrícula que lo apuntaban quedan sin paralelo. */
    public void delete(UUID courseId, UUID groupId) {
        CourseView c = courses.require(courseId);
        require(Capabilities.GROUP_MANAGE, c);
        groups.delete(find(courseId, groupId));
        groups.flush();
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

    private void require(String capability, CourseView c) {
        if (!permissions.has(AuthenticatedPrincipal.current().userId(), capability, c.nodeId())) throw new DomainException(ErrorCode.FORBIDDEN);
    }

    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}
