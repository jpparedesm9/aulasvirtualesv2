package cloud.aulasvirtuales.lms.media.internal.repo;

import cloud.aulasvirtuales.lms.media.internal.domain.MediaVideo;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MediaVideoRepository extends JpaRepository<MediaVideo, UUID> { }
