package cloud.aulasvirtuales.lms.media.internal.repo;

import cloud.aulasvirtuales.lms.media.internal.domain.MediaCollection;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MediaCollectionRepository extends JpaRepository<MediaCollection, UUID> { }
