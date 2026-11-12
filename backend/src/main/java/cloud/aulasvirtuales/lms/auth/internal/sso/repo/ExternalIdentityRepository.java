package cloud.aulasvirtuales.lms.auth.internal.sso.repo;

import cloud.aulasvirtuales.lms.auth.internal.sso.domain.ExternalIdentity;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ExternalIdentityRepository extends JpaRepository<ExternalIdentity, UUID> {
    Optional<ExternalIdentity> findByProviderAndSubject(String provider, String subject);

    Optional<ExternalIdentity> findByUserIdAndProvider(UUID userId, String provider);

    List<ExternalIdentity> findByUserId(UUID userId);

    long deleteByUserId(UUID userId);
}
