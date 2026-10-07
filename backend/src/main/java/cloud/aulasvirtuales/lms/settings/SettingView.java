package cloud.aulasvirtuales.lms.settings;

/** Vista de un ajuste para la API: los secretos nunca llevan valor, solo si existen y sus 4 últimos caracteres. */
public record SettingView(String key, boolean secret, boolean set, String value, String last4) { }
