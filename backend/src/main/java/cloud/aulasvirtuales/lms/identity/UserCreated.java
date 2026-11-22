package cloud.aulasvirtuales.lms.identity;

import java.util.UUID;

/**
 * Class: UserCreated
 *
 * Evento: Un administrador de la institución creó la cuenta {@code userId}. Se publica tras confirmar el alta; con {@code sendWelcome}
 * el módulo de autenticación envía el correo de bienvenida con un enlace para que la persona elija su contraseña.
 */
public record UserCreated(UUID userId, boolean sendWelcome) { }
