package cloud.aulasvirtuales.lms.identity;

/**
 * Class: NewUserWithoutPassword
 *
 * Datos de una cuenta que nace sin contraseña (carga masiva): la persona la elige después con el enlace de bienvenida.
 *
 * Parameters:
 *
 *    username    - Nombre de usuario ({@code [a-z0-9._-]}, 3 a 64 caracteres).
 *    email       - Correo.
 *    displayName - Nombre visible.
 *    locale      - Idioma; debe estar habilitado en la institución.
 *    nationalId  - Cédula o documento; nulo o en blanco = sin registrar.
 */
public record NewUserWithoutPassword(String username, String email, String displayName, String locale, String nationalId) {
    public NewUserWithoutPassword(String username, String email, String displayName, String locale) {
        this(username, email, displayName, locale, null);
    }
}
