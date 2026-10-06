package cloud.aulasvirtuales.lms.access.internal.repo;

import cloud.aulasvirtuales.lms.access.internal.domain.Role;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RoleRepository extends JpaRepository<Role, UUID> {
    Optional<Role> findByCode(String code);
    Optional<Role> findByArchetype(String archetype);
    List<Role> findAllByOrderBySortOrder();
}
