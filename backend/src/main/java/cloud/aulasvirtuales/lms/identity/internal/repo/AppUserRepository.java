package cloud.aulasvirtuales.lms.identity.internal.repo;

import cloud.aulasvirtuales.lms.identity.internal.domain.AppUser;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface AppUserRepository extends JpaRepository<AppUser, UUID> {
    Optional<AppUser> findByEmailIgnoreCase(String email);
    Optional<AppUser> findByUsername(String username);
    boolean existsByEmailIgnoreCase(String email);
    boolean existsByUsername(String username);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from AppUser u where u.id = :id")
    Optional<AppUser> findForUpdate(@Param("id") UUID id);

    @Query("""
            select u from AppUser u where u.status <> cloud.aulasvirtuales.lms.identity.internal.domain.UserStatus.SUSPENDED
              and (lower(u.displayName) like :pattern escape '\\' or lower(u.username) like :pattern escape '\\'
                   or lower(u.email) like :pattern escape '\\')""")
    Page<AppUser> search(@Param("pattern") String pattern, Pageable pageable);

    /** Cuentas ACTIVE que nunca han iniciado sesión; el patrón {@code %} (vacío) las trae todas. */
    @Query("""
            select u from AppUser u where u.status = cloud.aulasvirtuales.lms.identity.internal.domain.UserStatus.ACTIVE
              and u.lastLoginAt is null
              and (lower(u.displayName) like :pattern escape '\\' or lower(u.username) like :pattern escape '\\'
                   or lower(u.email) like :pattern escape '\\')""")
    Page<AppUser> searchNeverLoggedIn(@Param("pattern") String pattern, Pageable pageable);

    @Query("""
            select u.id from AppUser u where lower(u.displayName) like :pattern escape '\\'
              or lower(u.username) like :pattern escape '\\' or lower(u.email) like :pattern escape '\\'""")
    List<UUID> searchIds(@Param("pattern") String pattern, Pageable pageable);

    @Query("select u.id from AppUser u where u.status = cloud.aulasvirtuales.lms.identity.internal.domain.UserStatus.ACTIVE")
    List<UUID> activeIds();

    /**
     * Sustituye el hash por su versión con el algoritmo actual solo si sigue siendo el que se acaba de verificar: un cambio de contraseña
     * que se cuele entre la verificación y esto gana. Con transacción propia, porque quien verifica no tiene una abierta.
     */
    @Transactional
    @Modifying
    @Query("update AppUser u set u.passwordHash = :fresh, u.updatedAt = :now where u.id = :id and u.passwordHash = :verified")
    int replacePasswordHash(@Param("id") UUID id, @Param("verified") String verified, @Param("fresh") String fresh, @Param("now") Instant now);
}
