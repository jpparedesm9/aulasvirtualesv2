package cloud.aulasvirtuales.lms.settings;

/**
 * Class: SettingView
 *
 * Vista de un ajuste para la API: los secretos nunca llevan valor, solo si existen y sus 4 últimos caracteres.
 *
 * Parameters:
 *
 *    key    - Clave del ajuste.
 *    secret - true si es un secreto.
 *    set    - true si tiene valor guardado.
 *    value  - Valor en claro; siempre null en los secretos.
 *    last4  - Últimos 4 caracteres de un secreto definido (o el valor entero si mide 4 o menos); null en el resto.
 */
public record SettingView(String key, boolean secret, boolean set, String value, String last4) { }
