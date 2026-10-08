package cloud.aulasvirtuales.lms.material.internal.repo;

import cloud.aulasvirtuales.lms.material.internal.domain.TenantQuota;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TenantQuotaRepository extends JpaRepository<TenantQuota, UUID> { }
