package cloud.aulasvirtuales.lms.platform;

import java.util.Optional;
import java.util.UUID;

public interface PlatformAccounts {
    /**
     * Vacío si las credenciales no valen. Lanza {@code RATE_LIMITED} si la cuenta (exista o no) tiene cerrada la ventana de
     * intentos y {@code clientAddress} (la IP del cliente según {@code TrustedProxyResolver}) no es una dirección reconocida.
     */
    Optional<PlatformAccount> authenticate(String email, String rawPassword, String clientAddress);
    Optional<PlatformAccount> findById(UUID id);

    /** Verifica la contraseña actual (INVALID_CREDENTIALS si no coincide), valida la política y guarda la nueva. */
    void changePassword(UUID id, String currentRaw, String newRaw);
}
