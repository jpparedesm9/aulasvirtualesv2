package cloud.aulasvirtuales.lms.storage.internal.repo;

import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.internal.domain.Asset;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AssetRepository extends JpaRepository<Asset, UUID> {

    @Query("select coalesce(sum(a.sizeBytes), 0) from Asset a where a.purpose = :purpose and a.status = :status")
    long sumSizeBytes(@Param("purpose") AssetPurpose purpose, @Param("status") Asset.Status status);

    @Query("select coalesce(sum(a.sizeBytes), 0) from Asset a where a.purpose = :purpose and a.status = :status and a.createdAt >= :since")
    long sumSizeBytesSince(@Param("purpose") AssetPurpose purpose, @Param("status") Asset.Status status, @Param("since") java.time.Instant since);
}
