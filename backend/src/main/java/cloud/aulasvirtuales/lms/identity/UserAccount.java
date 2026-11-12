package cloud.aulasvirtuales.lms.identity;

import java.time.Instant;
import java.util.UUID;

/**
 * @param lastLoginAt último inicio de sesión; {@code null} = nunca ha entrado
 * @param nationalId cédula o documento de identidad; {@code null} = no registrado
 * @param hasPassword {@code false} en las cuentas creadas sin contraseña (carga masiva) hasta que la persona elige la suya
 */
public record UserAccount(UUID id, UUID tenantId, String username, String email, String displayName,
                          UserStatusView status, String locale, String timezone, String authMethod, boolean locked,
                          Instant lastLoginAt, boolean hasPassword, String nationalId) {
    public enum UserStatusView { PENDING, ACTIVE, SUSPENDED }
}
