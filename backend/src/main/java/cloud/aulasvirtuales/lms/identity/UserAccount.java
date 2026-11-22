package cloud.aulasvirtuales.lms.identity;

import java.time.Instant;
import java.util.UUID;

/**
 * Class: UserAccount
 *
 * Vista inmutable de una cuenta de usuario (nunca expone el hash de la contraseña).
 *
 * Parameters:
 *
 *    lastLoginAt - Último inicio de sesión; {@code null} = nunca ha entrado.
 *    nationalId  - Cédula o documento de identidad; {@code null} = no registrado.
 *    hasPassword - {@code false} en las cuentas creadas sin contraseña (carga masiva) hasta que la persona elige la suya.
 *    locked      - true si está bloqueada ahora por demasiados intentos fallidos.
 *    authMethod  - Método con el que se autentica la cuenta; {@code LOCAL} usa contraseña.
 */
public record UserAccount(UUID id, UUID tenantId, String username, String email, String displayName,
                          UserStatusView status, String locale, String timezone, String authMethod, boolean locked,
                          Instant lastLoginAt, boolean hasPassword, String nationalId) {
    /**
     * Enum: UserStatusView
     *
     * - PENDING: alta pública sin confirmar; no puede iniciar sesión.
     * - ACTIVE: puede iniciar sesión.
     * - SUSPENDED: deshabilitada.
     */
    public enum UserStatusView { PENDING, ACTIVE, SUSPENDED }
}
