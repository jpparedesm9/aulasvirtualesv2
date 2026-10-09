package cloud.aulasvirtuales.lms.site.internal.repo;

import cloud.aulasvirtuales.lms.site.internal.domain.SiteHomeRevision;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SiteHomeRevisionRepository extends JpaRepository<SiteHomeRevision, UUID> {
    List<SiteHomeRevision> findByOrderByVersionDesc();
}
