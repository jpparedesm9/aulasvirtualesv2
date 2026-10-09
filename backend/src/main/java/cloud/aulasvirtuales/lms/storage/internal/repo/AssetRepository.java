package cloud.aulasvirtuales.lms.storage.internal.repo;

import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.internal.domain.Asset;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AssetRepository extends JpaRepository<Asset, UUID> {

    @Query("select coalesce(sum(a.sizeBytes), 0) from Asset a where a.purpose = :purpose and a.status = :status")
    long sumSizeBytes(@Param("purpose") AssetPurpose purpose, @Param("status") Asset.Status status);

    @Query("select coalesce(sum(a.sizeBytes), 0) from Asset a where a.purpose = :purpose and a.status = :status and a.createdAt >= :since")
    long sumSizeBytesSince(@Param("purpose") AssetPurpose purpose, @Param("status") Asset.Status status, @Param("since") java.time.Instant since);

    @Query("select a.id from Asset a where a.status = :status and a.createdAt < :before")
    List<UUID> idsByStatusCreatedBefore(@Param("status") Asset.Status status, @Param("before") Instant before);

    @Query("select a.id from Asset a where a.status = :status and a.createdAt < :before and a.purpose <> :except")
    List<UUID> idsByStatusCreatedBeforeExcept(@Param("status") Asset.Status status, @Param("before") Instant before,
                                             @Param("except") AssetPurpose except);

    @Query("select a.id from Asset a where a.purpose = :purpose and a.status = :status and a.completedAt < :before")
    List<UUID> idsByPurposeStatusCompletedBefore(@Param("purpose") AssetPurpose purpose, @Param("status") Asset.Status status,
                                                 @Param("before") Instant before);
}
