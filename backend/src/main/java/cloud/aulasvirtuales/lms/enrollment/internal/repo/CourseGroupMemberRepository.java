package cloud.aulasvirtuales.lms.enrollment.internal.repo;

import cloud.aulasvirtuales.lms.enrollment.internal.domain.CourseGroupMember;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CourseGroupMemberRepository extends JpaRepository<CourseGroupMember, UUID> {
    List<CourseGroupMember> findByGroupId(UUID groupId);
    List<CourseGroupMember> findByCourseId(UUID courseId);
    Optional<CourseGroupMember> findByGroupIdAndUserId(UUID groupId, UUID userId);
    List<CourseGroupMember> findByCourseIdAndUserIdIn(UUID courseId, Collection<UUID> userIds);
}
