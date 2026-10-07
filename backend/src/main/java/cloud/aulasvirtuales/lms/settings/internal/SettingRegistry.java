package cloud.aulasvirtuales.lms.settings.internal;

import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.net.URI;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

/** Registro de claves conocidas: tipo (secreto o no) y validador (devuelve el motivo del rechazo, o null si es válido). */
final class SettingRegistry {

    record Definition(String key, boolean secret, Function<String, String> validator) { }

    private static final Pattern BUCKET = Pattern.compile("^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$");
    private static final Pattern REGION = Pattern.compile("^[a-z0-9-]{1,32}$");
    private static final Pattern CREDENTIAL = Pattern.compile("^\\S{8,256}$");

    private static final Map<String, Definition> DEFINITIONS = Map.of(
            SettingKeys.STORAGE_ENDPOINT, new Definition(SettingKeys.STORAGE_ENDPOINT, false, SettingRegistry::endpoint),
            SettingKeys.STORAGE_REGION, new Definition(SettingKeys.STORAGE_REGION, false, v -> REGION.matcher(v).matches() ? null : "región no válida"),
            SettingKeys.STORAGE_BUCKET, new Definition(SettingKeys.STORAGE_BUCKET, false, v -> BUCKET.matcher(v).matches() ? null : "nombre de bucket no válido"),
            SettingKeys.STORAGE_ACCESS_KEY, new Definition(SettingKeys.STORAGE_ACCESS_KEY, true, v -> CREDENTIAL.matcher(v).matches() ? null : "access key no válida"),
            SettingKeys.STORAGE_SECRET_KEY, new Definition(SettingKeys.STORAGE_SECRET_KEY, true, v -> CREDENTIAL.matcher(v).matches() ? null : "secret key no válida"),
            SettingKeys.STORAGE_PUBLIC_BASE_URL, new Definition(SettingKeys.STORAGE_PUBLIC_BASE_URL, false, SettingRegistry::publicBaseUrl));

    private SettingRegistry() { }

    static Definition require(String key) {
        Definition d = DEFINITIONS.get(key);
        if (d == null) throw new DomainException(ErrorCode.VALIDATION, "unknown setting: " + key);
        return d;
    }

    private static String endpoint(String v) {
        URI u = parse(v);
        if (u == null || u.getHost() == null) return "URL no válida";
        if (u.getUserInfo() != null) return "no debe incluir credenciales";
        boolean loopback = "localhost".equalsIgnoreCase(u.getHost()) || "127.0.0.1".equals(u.getHost());
        boolean ok = "https".equals(u.getScheme()) || ("http".equals(u.getScheme()) && loopback);
        if (!ok) return "debe ser https (http solo para localhost)";
        if (u.getRawPath() != null && !u.getRawPath().isEmpty() && !"/".equals(u.getRawPath())) return "no debe incluir ruta";
        if (u.getRawQuery() != null) return "no debe incluir parámetros";
        return null;
    }

    private static String publicBaseUrl(String v) {
        URI u = parse(v);
        if (u == null || u.getHost() == null || !"https".equals(u.getScheme().toLowerCase(Locale.ROOT))) return "debe ser una URL https";
        return null;
    }

    private static URI parse(String v) {
        try {
            URI u = URI.create(v);
            return u.getScheme() == null ? null : u;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
