package cloud.aulasvirtuales.lms.identity;

/** Datos de una cuenta que nace al entrar con Google o Microsoft: sin contraseña, el usuario se genera del correo.
 * {@code locale} nulo o no habilitado = el primer idioma de la institución. */
public record NewUserFromProvider(String email, String displayName, String locale) { }
