package cloud.aulasvirtuales.lms.platform.internal;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface PlatformUserRepository extends JpaRepository<PlatformUser, UUID> {
    @Query("select u from PlatformUser u where lower(u.email) = lower(:email)")
    Optional<PlatformUser> findByEmailIgnoreCase(@Param("email") String email);

    @Modifying
    @Transactional
    @Query("update PlatformUser u set u.passwordHash = :hash where u.id = :id")
    int updatePasswordHash(@Param("id") UUID id, @Param("hash") String hash);
}
