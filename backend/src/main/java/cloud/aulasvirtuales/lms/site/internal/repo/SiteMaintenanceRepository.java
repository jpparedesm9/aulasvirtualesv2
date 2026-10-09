package cloud.aulasvirtuales.lms.site.internal.repo;

import cloud.aulasvirtuales.lms.site.internal.domain.SiteMaintenanceEntity;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SiteMaintenanceRepository extends JpaRepository<SiteMaintenanceEntity, UUID> { }
