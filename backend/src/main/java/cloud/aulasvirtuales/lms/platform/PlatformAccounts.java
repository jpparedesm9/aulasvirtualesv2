package cloud.aulasvirtuales.lms.platform;

import java.util.Optional;
import java.util.UUID;

public interface PlatformAccounts {
    Optional<PlatformAccount> authenticate(String email, String rawPassword);
    Optional<PlatformAccount> findById(UUID id);

    /** Verifica la contraseña actual (INVALID_CREDENTIALS si no coincide), valida la política y guarda la nueva. */
    void changePassword(UUID id, String currentRaw, String newRaw);
}
