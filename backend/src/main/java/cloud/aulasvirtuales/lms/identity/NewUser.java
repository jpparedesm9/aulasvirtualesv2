package cloud.aulasvirtuales.lms.identity;

/**
 * Class: NewUser
 *
 * Datos de una cuenta nueva con contraseña. El usuario se guarda en minúsculas y recortado, y el correo recortado.
 *
 * Parameters:
 *
 *    username    - Nombre de usuario.
 *    email       - Correo.
 *    displayName - Nombre visible.
 *    rawPassword - Contraseña en claro; no se mira si se entrega una {@link PreparedPassword}.
 *    locale      - Idioma de la cuenta.
 */
public record NewUser(String username, String email, String displayName, String rawPassword, String locale) { }
