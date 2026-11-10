package cloud.aulasvirtuales.lms.enrollment.internal.repo;

import cloud.aulasvirtuales.lms.enrollment.internal.domain.CourseGroupMember;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CourseGroupMemberRepository extends JpaRepository<CourseGroupMember, UUID> {
}
