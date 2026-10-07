package cloud.aulasvirtuales.lms.backup.internal.repo;

import cloud.aulasvirtuales.lms.backup.internal.domain.BackupJob;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BackupJobRepository extends JpaRepository<BackupJob, UUID> {
    Page<BackupJob> findAllByOrderByCreatedAtDesc(Pageable pageable);
    List<BackupJob> findByStatusAndStartedAtBefore(BackupJob.Status status, Instant before);
    List<BackupJob> findByKindAndTriggerAndStatusOrderByCreatedAtDesc(BackupJob.Kind kind, BackupJob.Trigger trigger, BackupJob.Status status);
}
