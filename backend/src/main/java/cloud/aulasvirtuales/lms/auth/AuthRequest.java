package cloud.aulasvirtuales.lms.auth;

/**
 * Class: AuthRequest
 *
 * Credenciales presentadas al iniciar sesión.
 *
 * Parameters:
 *
 *    login    - Nombre de usuario o correo.
 *    password - Contraseña en claro.
 */
public record AuthRequest(String login, String password) { }
