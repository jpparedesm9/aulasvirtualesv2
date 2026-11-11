package cloud.aulasvirtuales.lms.userimport.internal.repo;

import cloud.aulasvirtuales.lms.userimport.internal.domain.UserImportJob;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserImportJobRepository extends JpaRepository<UserImportJob, UUID> {
}
