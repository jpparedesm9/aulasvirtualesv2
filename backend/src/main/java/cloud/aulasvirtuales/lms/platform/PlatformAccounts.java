package cloud.aulasvirtuales.lms.platform;

import java.util.Optional;
import java.util.UUID;

/**
 * Interface: PlatformAccounts
 *
 * API del módulo platform para las cuentas de superadministración de la plataforma (distintas de los usuarios de las instituciones).
 */
public interface PlatformAccounts {

    /**
     * Function: authenticate
     *
     * Valida las credenciales de una cuenta de plataforma.
     *
     * Parameters:
     *
     *    email         - Correo de la cuenta.
     *    rawPassword   - Contraseña en claro.
     *    clientAddress - IP del cliente según {@code TrustedProxyResolver}.
     *
     * Returns:
     *
     *    Vacío si las credenciales no valen.
     *
     * Throws:
     *
     *    RATE_LIMITED si la cuenta (exista o no) tiene cerrada la ventana de intentos y {@code clientAddress} no es una dirección
     *    reconocida.
     */
    Optional<PlatformAccount> authenticate(String email, String rawPassword, String clientAddress);
    Optional<PlatformAccount> findById(UUID id);

    /**
     * Function: changePassword
     *
     * Verifica la contraseña actual (INVALID_CREDENTIALS si no coincide), valida la política y guarda la nueva.
     */
    void changePassword(UUID id, String currentRaw, String newRaw);
}
