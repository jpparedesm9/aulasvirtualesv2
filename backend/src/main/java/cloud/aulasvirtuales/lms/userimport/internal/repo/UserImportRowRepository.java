package cloud.aulasvirtuales.lms.userimport.internal.repo;

import cloud.aulasvirtuales.lms.userimport.internal.domain.UserImportRow;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserImportRowRepository extends JpaRepository<UserImportRow, UUID> {
    List<UserImportRow> findByJobIdOrderByLine(UUID jobId);
}
