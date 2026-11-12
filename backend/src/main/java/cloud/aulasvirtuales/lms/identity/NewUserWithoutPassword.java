package cloud.aulasvirtuales.lms.identity;

/** Datos de una cuenta que nace sin contraseña (carga masiva): la persona la elige después con el enlace de bienvenida.
 * {@code nationalId}: cédula o documento; nulo o en blanco = sin registrar. */
public record NewUserWithoutPassword(String username, String email, String displayName, String locale, String nationalId) {
    public NewUserWithoutPassword(String username, String email, String displayName, String locale) {
        this(username, email, displayName, locale, null);
    }
}
