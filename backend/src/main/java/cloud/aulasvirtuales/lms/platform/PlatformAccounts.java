package cloud.aulasvirtuales.lms.platform;

import java.util.Optional;
import java.util.UUID;

public interface PlatformAccounts {
    Optional<PlatformAccount> authenticate(String email, String rawPassword);
    Optional<PlatformAccount> findById(UUID id);
}
