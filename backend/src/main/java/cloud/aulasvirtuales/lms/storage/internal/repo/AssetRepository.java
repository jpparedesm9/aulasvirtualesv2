package cloud.aulasvirtuales.lms.storage.internal.repo;

import cloud.aulasvirtuales.lms.storage.internal.domain.Asset;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AssetRepository extends JpaRepository<Asset, UUID> { }
