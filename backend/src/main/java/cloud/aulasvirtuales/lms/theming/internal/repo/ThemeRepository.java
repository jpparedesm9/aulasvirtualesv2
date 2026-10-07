package cloud.aulasvirtuales.lms.theming.internal.repo;

import cloud.aulasvirtuales.lms.theming.internal.domain.Theme;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ThemeRepository extends JpaRepository<Theme, String> {
    List<Theme> findAllByOrderBySortOrder();
    List<Theme> findByEnabledTrueOrderBySortOrder();
}
