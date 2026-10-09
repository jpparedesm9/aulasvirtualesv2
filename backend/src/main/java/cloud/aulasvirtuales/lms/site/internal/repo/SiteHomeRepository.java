package cloud.aulasvirtuales.lms.site.internal.repo;

import cloud.aulasvirtuales.lms.site.internal.domain.SiteHomeEntity;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SiteHomeRepository extends JpaRepository<SiteHomeEntity, UUID> { }
