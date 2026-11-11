package cloud.aulasvirtuales.lms.userimport.internal.repo;

import cloud.aulasvirtuales.lms.userimport.internal.domain.WelcomeQueueEntry;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WelcomeQueueRepository extends JpaRepository<WelcomeQueueEntry, UUID> {
    List<WelcomeQueueEntry> findByStatusOrderByCreatedAt(WelcomeQueueEntry.Status status, Pageable page);
}
