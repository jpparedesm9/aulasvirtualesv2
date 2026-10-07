package cloud.aulasvirtuales.lms.theming.internal.repo;

import cloud.aulasvirtuales.lms.theming.internal.domain.TenantTheme;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TenantThemeRepository extends JpaRepository<TenantTheme, UUID> {
    Optional<TenantTheme> findFirstByOrderByUpdatedAtDesc();   // con RLS + @TenantId solo hay una fila visible
}
