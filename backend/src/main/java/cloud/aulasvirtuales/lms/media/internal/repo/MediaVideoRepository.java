package cloud.aulasvirtuales.lms.media.internal.repo;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.internal.domain.MediaVideo;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface MediaVideoRepository extends JpaRepository<MediaVideo, UUID> {

    Optional<MediaVideo> findByProviderAndExternalId(MediaProvider provider, String externalId);

    /** Uso de cuota de vídeo de la institución actual (la RLS acota a ella). FAILED no cuenta. */
    @Query(value = """
            SELECT CAST(coalesce(sum(CASE
                     WHEN status = 'READY' THEN coalesce(nullif(size_bytes, 0), declared_size_bytes, 0)
                     WHEN status IN ('CREATED','UPLOADING','PROCESSING') THEN coalesce(declared_size_bytes, 0)
                     ELSE 0 END), 0) AS bigint)
            FROM media_video WHERE provider = 'BUNNY'""", nativeQuery = true)
    long bunnyBytesInUse();
}
