package cloud.aulasvirtuales.lms.auth;

import java.util.UUID;

/**
 * Class: AuthOutcome
 *
 * Resultado de una autenticación correcta.
 *
 * Parameters:
 *
 *    userId - Usuario autenticado.
 *    locale - Idioma preferido de la cuenta.
 */
public record AuthOutcome(UUID userId, String locale) { }
