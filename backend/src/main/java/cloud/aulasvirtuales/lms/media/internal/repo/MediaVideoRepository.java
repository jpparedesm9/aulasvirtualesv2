package cloud.aulasvirtuales.lms.media.internal.repo;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.media.internal.domain.MediaVideo;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MediaVideoRepository extends JpaRepository<MediaVideo, UUID> {

    Optional<MediaVideo> findByProviderAndExternalId(MediaProvider provider, String externalId);

    /** SELECT … FOR UPDATE: serializa webhook y sondeo sobre el mismo vídeo. Filtra por tenant (@TenantId) y busca por PK. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from MediaVideo v where v.id = :id")
    Optional<MediaVideo> lockById(@Param("id") UUID id);

    /**
     * Uso de cuota de vídeo de la institución actual (la RLS acota a ella): READY por su tamaño real; Bunny pendiente por lo declarado;
     * S3 CREATED solo si se pidió desde {@code pendingSince} (lo más viejo se considera abandonado y lo borra la limpieza). FAILED no cuenta.
     */
    @Query(value = """
            SELECT CAST(coalesce(sum(CASE
                     WHEN status = 'READY' THEN coalesce(nullif(size_bytes, 0), declared_size_bytes, 0)
                     WHEN provider = 'BUNNY' AND status IN ('CREATED','UPLOADING','PROCESSING') THEN coalesce(declared_size_bytes, 0)
                     WHEN provider = 'S3' AND status = 'CREATED' AND created_at >= :pendingSince THEN coalesce(declared_size_bytes, 0)
                     ELSE 0 END), 0) AS bigint)
            FROM media_video WHERE provider IN ('BUNNY','S3')""", nativeQuery = true)
    long videoBytesInUse(@Param("pendingSince") Instant pendingSince);

    @Query("select v.id from MediaVideo v where v.provider = :provider and v.status in :statuses and v.createdAt < :before")
    List<UUID> idsCreatedBefore(@Param("provider") MediaProvider provider, @Param("statuses") Collection<VideoStatus> statuses,
                                @Param("before") Instant before);
}
