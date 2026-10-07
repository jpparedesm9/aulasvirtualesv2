package cloud.aulasvirtuales.lms.theming.internal.repo;

import cloud.aulasvirtuales.lms.theming.internal.domain.TenantTheme;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface TenantThemeRepository extends JpaRepository<TenantTheme, UUID> {
    Optional<TenantTheme> findFirstByOrderByUpdatedAtDesc();   // con RLS + @TenantId solo hay una fila visible

    /** Igual que la anterior pero con bloqueo de escritura: serializa las actualizaciones concurrentes del tenant. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from TenantTheme t order by t.updatedAt desc limit 1")
    Optional<TenantTheme> findForUpdate();
}
