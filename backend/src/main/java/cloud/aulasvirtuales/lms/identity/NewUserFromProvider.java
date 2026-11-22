package cloud.aulasvirtuales.lms.identity;

/**
 * Class: NewUserFromProvider
 *
 * Datos de una cuenta que nace al entrar con Google o Microsoft: sin contraseña, el usuario se genera del correo.
 *
 * Parameters:
 *
 *    email       - Correo verificado por el proveedor.
 *    displayName - Nombre; si falta se usa la parte local del correo.
 *    locale      - Idioma; nulo o no habilitado = el primer idioma de la institución.
 */
public record NewUserFromProvider(String email, String displayName, String locale) { }
