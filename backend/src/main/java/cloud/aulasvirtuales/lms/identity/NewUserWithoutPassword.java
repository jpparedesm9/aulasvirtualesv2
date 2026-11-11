package cloud.aulasvirtuales.lms.identity;

/** Datos de una cuenta que nace sin contraseña (carga masiva): la persona la elige después con el enlace de bienvenida. */
public record NewUserWithoutPassword(String username, String email, String displayName, String locale) { }
