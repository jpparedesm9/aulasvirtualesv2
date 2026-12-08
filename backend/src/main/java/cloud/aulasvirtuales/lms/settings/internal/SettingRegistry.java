package cloud.aulasvirtuales.lms.settings.internal;

import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.net.URI;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Class: SettingRegistry
 *
 * Registry of known keys: type (secret or not) and validator (returns the rejection reason, or null if valid). A key that is not
 * here cannot be read, stored or deleted. The format validators prevent injection in headers or paths (e.g. the Cloudflare account id
 * and the email addresses) and bound quotas to a sanity maximum.
 */
final class SettingRegistry {

    record Definition(String key, boolean secret, Function<String, String> validator) { }

    private static final Pattern BUCKET = Pattern.compile("^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$");
    private static final Pattern REGION = Pattern.compile("^[a-z0-9-]{1,32}$");
    private static final Pattern CREDENTIAL = Pattern.compile("^\\S{8,256}$");
    private static final Pattern LIBRARY_ID = Pattern.compile("^[0-9]{1,12}$");
    /** DNS host without scheme, port or path, with at least one dot and not a literal IPv4 (e.g. vz-1234abcd-567.b-cdn.net). */
    private static final Pattern HOSTNAME = Pattern.compile("^(?=.{1,253}$)(?!\\d{1,3}(?:\\.\\d{1,3}){3}$)[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$");

    private static final Pattern VS_PROJECT_ID = Pattern.compile("^prj_[0-9A-HJKMNP-TV-Z]{26}$");
    private static final Pattern VS_API_KEY = Pattern.compile("^vp_[A-Za-z0-9_-]{20,256}$");
    private static final Pattern VS_PLAYBACK_SECRET = Pattern.compile("^[0-9a-f]{64}$");
    private static final Pattern VS_WEBHOOK_SECRET = Pattern.compile("^[A-Za-z0-9_-]{32,256}$");
    private static final Pattern VS_PROFILE = Pattern.compile("^[^\\p{Cc}]{1,100}$");
    private static final Pattern VS_ANALYSIS_LANGUAGE = Pattern.compile("^[a-z]{2,3}(-[A-Za-z]{2,4})?$");

    private static final Pattern AWS_REGION = Pattern.compile("^[a-z]{2}-[a-z]+-\\d$");
    private static final Pattern AWS_KEY = Pattern.compile("^\\S{16,128}$");
    private static final Pattern API_KEY = Pattern.compile("^\\S{16,256}$");
    /** Cloudflare account id: it goes in the API path, so only its real shape (32 hex) is admitted. */
    private static final Pattern CLOUDFLARE_ACCOUNT = Pattern.compile("^[0-9a-fA-F]{32}$");

    private static final Pattern UUID_FORM = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    /** R2 bucket for the recordings tray: lowercase, digits and hyphens (no dots, which complicate virtual-host TLS). */
    private static final Pattern RTK_BUCKET = Pattern.compile("^[a-z0-9][a-z0-9-]{1,61}[a-z0-9]$");
    /** Token or key that travels in a header or in JSON: non-empty and with no spaces or control characters. */
    private static final Pattern RTK_SECRET = Pattern.compile("^\\S{1,512}$");
    private static final Pattern RTK_PRESET = Pattern.compile("^[A-Za-z0-9_.-]{1,64}$");
    /** Nexora tenant key: the "nx_" prefix and a rest with no spaces or control characters (it travels in the Authorization header). */
    private static final Pattern NEXORA_KEY_FORMAT = Pattern.compile("^nx_\\S{1,253}$");
    /** HMAC secret of the Nexora webhooks: opaque text with no spaces or control characters. */
    private static final Pattern NEXORA_SECRET_FORMAT = Pattern.compile("^\\S{8,512}$");
    private static final Set<String> MEETING_PROVIDERS = Set.of("REALTIMEKIT", "NEXORA");
    /** Simple address (local@domain.tld): no name, angle brackets, spaces or line breaks, to prevent header injection. */
    private static final Pattern EMAIL = Pattern.compile("^(?=.{1,254}$)[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*\\.[A-Za-z]{2,}$");
    private static final Set<String> MAIL_PROVIDERS = Set.of("log", "brevo", "cloudflare");
    private static final int MAX_DISPLAY_NAME = 100;

    private static final Pattern PAYPAL_CREDENTIAL = Pattern.compile("^[A-Za-z0-9_-]{20,128}$");
    private static final Pattern PAYPAL_ID = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");
    private static final Pattern WEBHOOK_ID = Pattern.compile("^[A-Z0-9]{10,32}$");

    /** Basic Auth user of the PagoPlux webhook: printable ASCII without spaces and without «:» (it separates user and password in the header). */
    private static final Pattern PAGOPLUX_CLIENT_ID = Pattern.compile("^[\\x21-\\x7E&&[^:]]{1,128}$");
    /** Basic Auth password of the PagoPlux webhook: printable ASCII without spaces (Basic's character set is ambiguous outside it). */
    private static final Pattern PAGOPLUX_CLIENT_SECRET = Pattern.compile("^[\\x21-\\x7E]{8,256}$");
    private static final Set<String> PAGOPLUX_TAX_MODES = Set.of("BASE0", "BASE12");
    private static final int MAX_ESTABLISHMENT_NAME = 80;

    /** Google client id (...apps.googleusercontent.com) or Microsoft's (GUID): a token without spaces. */
    private static final Pattern OIDC_CLIENT_ID = Pattern.compile("^\\S{8,256}$");
    private static final Pattern OIDC_CLIENT_SECRET = Pattern.compile("^\\S{8,512}$");

    private static final long MAX_BYTES = 1L << 50;   // 1 PiB: sanity limit for quotas

    private static final Map<String, Definition> DEFINITIONS = Map.ofEntries(
            def(SettingKeys.STORAGE_ENDPOINT, false, SettingRegistry::endpoint),
            def(SettingKeys.STORAGE_REGION, false, v -> REGION.matcher(v).matches() ? null : "región no válida"),
            def(SettingKeys.STORAGE_BUCKET, false, v -> BUCKET.matcher(v).matches() ? null : "nombre de bucket no válido"),
            def(SettingKeys.STORAGE_ACCESS_KEY, true, v -> CREDENTIAL.matcher(v).matches() ? null : "access key no válida"),
            def(SettingKeys.STORAGE_SECRET_KEY, true, v -> CREDENTIAL.matcher(v).matches() ? null : "secret key no válida"),
            def(SettingKeys.STORAGE_PUBLIC_BASE_URL, false, SettingRegistry::publicBaseUrl),
            def(SettingKeys.STORAGE_PATH_STYLE, false, v -> v.equals("on") || v.equals("off") ? null : "valor no válido (on u off)"),
            def(SettingKeys.STORAGE_CONDITIONAL_PUT, false, v -> v.equals("on") || v.equals("off") ? null : "valor no válido (on u off)"),
            def(SettingKeys.MATERIAL_DEFAULT_FILE_BYTES_LIMIT, false, SettingRegistry::bytes),
            def(SettingKeys.MATERIAL_DEFAULT_MAX_FILE_BYTES, false, SettingRegistry::bytes),
            def(SettingKeys.MATERIAL_DEFAULT_VIDEO_BYTES_LIMIT, false, SettingRegistry::bytes),
            def(SettingKeys.MATERIAL_DEFAULT_MAX_VIDEO_BYTES, false, SettingRegistry::bytes),
            def(SettingKeys.BUNNY_LIBRARY_ID, false, v -> LIBRARY_ID.matcher(v).matches() ? null : "id de biblioteca no válido"),
            def(SettingKeys.BUNNY_API_KEY, true, v -> CREDENTIAL.matcher(v).matches() ? null : "clave API no válida"),
            def(SettingKeys.BUNNY_TOKEN_KEY, true, v -> CREDENTIAL.matcher(v).matches() ? null : "clave de token no válida"),
            def(SettingKeys.BUNNY_READONLY_KEY, true, v -> CREDENTIAL.matcher(v).matches() ? null : "clave de solo lectura no válida"),
            def(SettingKeys.BUNNY_CDN_HOST, false, v -> HOSTNAME.matcher(v).matches() ? null : "host del CDN no válido (sin https:// ni ruta)"),
            def(SettingKeys.VIDEO_SERVICE_API_BASE_URL, false, SettingRegistry::apiBaseUrl),
            def(SettingKeys.VIDEO_SERVICE_DELIVERY_BASE_URL, false, SettingRegistry::apiBaseUrl),
            def(SettingKeys.VIDEO_SERVICE_PROJECT_ID, false, v -> VS_PROJECT_ID.matcher(v).matches() ? null : "id de proyecto no válido (prj_ y 26 caracteres)"),
            def(SettingKeys.VIDEO_SERVICE_API_KEY, true, v -> VS_API_KEY.matcher(v).matches() ? null : "clave de proyecto no válida (vp_…)"),
            def(SettingKeys.VIDEO_SERVICE_PLAYBACK_SECRET, true, v -> VS_PLAYBACK_SECRET.matcher(v).matches() ? null : "secreto de reproducción no válido (64 hexadecimales en minúscula)"),
            def(SettingKeys.VIDEO_SERVICE_WEBHOOK_SECRET, true, v -> VS_WEBHOOK_SECRET.matcher(v).matches() ? null : "secreto de webhooks no válido"),
            def(SettingKeys.VIDEO_SERVICE_PROFILE, false, v -> VS_PROFILE.matcher(v).matches() ? null : "nombre de perfil no válido (1 a 100 caracteres sin control)"),
            def(SettingKeys.VIDEO_SERVICE_ANALYSIS, false, v -> v.equals("on") || v.equals("off") ? null : "valor no válido (on u off)"),
            def(SettingKeys.VIDEO_SERVICE_ANALYSIS_LANGUAGE, false, v -> VS_ANALYSIS_LANGUAGE.matcher(v).matches() ? null : "idioma no válido (p. ej. es o pt-BR)"),
            def(SettingKeys.VIDEO_SERVICE_SECRETS_VERSION, false, v -> v.matches("[0-9a-f]{64}") ? null : "huella no válida"),
            def(SettingKeys.VIDEO_SERVICE_REGISTERED_WEBHOOK_URL, false, v -> v.length() <= 4096 ? null : "URL demasiado larga"),
            def(SettingKeys.DOCUMENTS_API_KEY, true, v -> VS_API_KEY.matcher(v).matches() ? null : "clave de proyecto no válida (vp_…)"),
            def(SettingKeys.DOCUMENTS_PROJECT_ID, false, v -> VS_PROJECT_ID.matcher(v).matches() ? null : "id de proyecto no válido (prj_ y 26 caracteres)"),
            def(SettingKeys.DOCUMENTS_WEBHOOK_SECRET, true, v -> VS_WEBHOOK_SECRET.matcher(v).matches() ? null : "secreto de webhooks no válido"),
            def(SettingKeys.DOCUMENTS_SECRETS_VERSION, false, v -> v.matches("[0-9a-f]{64}") ? null : "huella no válida"),
            def(SettingKeys.DOCUMENTS_OCR, false, v -> v.equals("on") || v.equals("off") ? null : "valor no válido (on u off)"),
            def(SettingKeys.DOCUMENTS_REGISTERED_WEBHOOK_URL, false, v -> v.length() <= 4096 ? null : "URL demasiado larga"),
            def(SettingKeys.AI_BEDROCK_REGION, false, v -> AWS_REGION.matcher(v).matches() ? null : "región de AWS no válida (p. ej. us-east-1)"),
            def(SettingKeys.AI_BEDROCK_ACCESS_KEY, true, v -> AWS_KEY.matcher(v).matches() ? null : "access key no válida"),
            def(SettingKeys.AI_BEDROCK_SECRET_KEY, true, v -> AWS_KEY.matcher(v).matches() ? null : "secret key no válida"),
            def(SettingKeys.AI_DEEPINFRA_API_KEY, true, v -> API_KEY.matcher(v).matches() ? null : "clave API no válida"),
            def(SettingKeys.AI_DEEPINFRA_BASE_URL, false, SettingRegistry::apiBaseUrl),
            def(SettingKeys.AI_ANTHROPIC_API_KEY, true, v -> API_KEY.matcher(v).matches() ? null : "clave API no válida"),
            def(SettingKeys.AI_ANTHROPIC_BASE_URL, false, SettingRegistry::apiBaseUrl),
            def(SettingKeys.AI_QUEUE_MAX_WAIT_MS, false, range(1_000, 90_000)),
            def(SettingKeys.AI_QUEUE_FALLBACK_WAIT_MS, false, range(0, 30_000)),
            def(SettingKeys.AI_CACHE_CHAT_TTL_HOURS, false, range(0, 720)),
            def(SettingKeys.AI_CACHE_EMBEDDING_TTL_DAYS, false, range(0, 365)),
            def(SettingKeys.AI_PROVIDER_TIMEOUT_MS, false, range(5_000, 120_000)),
            def(SettingKeys.AI_RETRY_FAST_FAIL_MS, false, range(0, 30_000)),
            def(SettingKeys.MAIL_PROVIDER, false, v -> MAIL_PROVIDERS.contains(v) ? null : "proveedor no válido (cloudflare, brevo o log)"),
            def(SettingKeys.MAIL_FROM_ADDRESS, false, v -> EMAIL.matcher(v).matches() ? null : "dirección de correo no válida (sin nombre ni separadores)"),
            def(SettingKeys.MAIL_FROM_NAME, false, SettingRegistry::displayName),
            def(SettingKeys.REALTIMEKIT_ACCOUNT_ID, false, v -> CLOUDFLARE_ACCOUNT.matcher(v).matches() ? null : "id de cuenta de Cloudflare no válido (32 caracteres hexadecimales)"),
            def(SettingKeys.REALTIMEKIT_APP_ID, false, v -> UUID_FORM.matcher(v).matches() ? null : "id de app de RealtimeKit no válido (uuid)"),
            def(SettingKeys.REALTIMEKIT_API_TOKEN, true, v -> RTK_SECRET.matcher(v).matches() ? null : "token API no válido"),
            def(SettingKeys.REALTIMEKIT_INBOX_BUCKET, false, v -> RTK_BUCKET.matcher(v).matches() ? null : "nombre de bucket no válido (minúsculas, dígitos y guiones, 3 a 63 caracteres)"),
            def(SettingKeys.REALTIMEKIT_INBOX_ACCESS_KEY, true, v -> RTK_SECRET.matcher(v).matches() ? null : "access key no válida"),
            def(SettingKeys.REALTIMEKIT_INBOX_SECRET_KEY, true, v -> RTK_SECRET.matcher(v).matches() ? null : "secret key no válida"),
            def(SettingKeys.REALTIMEKIT_PRESET_HOST, false, v -> RTK_PRESET.matcher(v).matches() ? null : "nombre de preset no válido"),
            def(SettingKeys.REALTIMEKIT_PRESET_PARTICIPANT, false, v -> RTK_PRESET.matcher(v).matches() ? null : "nombre de preset no válido"),
            def(SettingKeys.NEXORA_API_KEY, true, v -> NEXORA_KEY_FORMAT.matcher(v).matches() ? null : "clave de Nexora no válida (nx_ y el resto sin espacios)"),
            def(SettingKeys.NEXORA_BASE_URL, false, SettingRegistry::apiBaseUrl),
            def(SettingKeys.NEXORA_WEBHOOK_SECRET, true, v -> NEXORA_SECRET_FORMAT.matcher(v).matches() ? null : "secreto de webhooks no válido"),
            def(SettingKeys.MEETINGS_PROVIDER, false, v -> MEETING_PROVIDERS.contains(v) ? null : "proveedor no válido (REALTIMEKIT o NEXORA)"),
            def(SettingKeys.MAIL_REPLY_TO, false, v -> EMAIL.matcher(v).matches() ? null : "dirección de correo no válida (sin nombre ni separadores)"),
            def(SettingKeys.MAIL_BREVO_API_KEY, true, v -> API_KEY.matcher(v).matches() ? null : "clave API no válida"),
            def(SettingKeys.MAIL_CLOUDFLARE_ACCOUNT_ID, false, v -> CLOUDFLARE_ACCOUNT.matcher(v).matches() ? null : "id de cuenta de Cloudflare no válido (32 caracteres hexadecimales)"),
            def(SettingKeys.MAIL_CLOUDFLARE_API_TOKEN, true, v -> API_KEY.matcher(v).matches() ? null : "token API no válido"),
            def(SettingKeys.PAYPAL_MODE, false, v -> v.equals("sandbox") || v.equals("live") ? null : "modo no válido (sandbox o live)"),
            def(SettingKeys.PAYPAL_CLIENT_ID, false, v -> PAYPAL_CREDENTIAL.matcher(v).matches() ? null : "client id no válido"),
            def(SettingKeys.PAYPAL_CLIENT_SECRET, true, v -> PAYPAL_CREDENTIAL.matcher(v).matches() ? null : "client secret no válido"),
            def(SettingKeys.PAYPAL_WEBHOOK_ID, false, v -> WEBHOOK_ID.matcher(v).matches() ? null : "id de webhook no válido"),
            def(SettingKeys.PAYPAL_PRODUCT_ID, false, v -> PAYPAL_ID.matcher(v).matches() ? null : "id de producto no válido"),
            def(SettingKeys.BILLING_ANNUAL_DISCOUNT_PCT, false, range(0, 90)),
            def(SettingKeys.BILLING_GRACE_DAYS, false, range(0, 30)),
            def(SettingKeys.BILLING_SALES_CONTACT_URL, false, SettingRegistry::contactUrl),
            def(SettingKeys.BILLING_WITHDRAWAL_COMMISSION_PCT, false, range(0, 50)),
            def(SettingKeys.BILLING_WITHDRAWAL_MIN_CENTS, false, range(100, 10_000_000)),
            def(SettingKeys.BILLING_CONTACT_EMAIL, false, v -> EMAIL.matcher(v).matches() ? null : "dirección de correo no válida (sin nombre ni separadores)"),
            def(SettingKeys.BILLING_HOLD_DAYS, false, range(0, 180)),
            def(SettingKeys.BILLING_ANNUAL_FREE_MONTHS, false, range(0, 6)),
            def(SettingKeys.BILLING_PROCESSOR_FEE_BP, false, range(0, 2000)),
            def(SettingKeys.BILLING_PROCESSOR_FEE_FIXED_CENTS, false, range(0, 500)),
            def(SettingKeys.BILLING_PAGOPLUX_FEE_BP, false, range(0, 2000)),
            def(SettingKeys.BILLING_PAGOPLUX_FEE_FIXED_CENTS, false, range(0, 500)),
            def(SettingKeys.BILLING_PAGOPLUX_TAX_MODE, false, v -> PAGOPLUX_TAX_MODES.contains(v) ? null : "base de impuesto no válida (BASE0 o BASE12)"),
            def(SettingKeys.PAGOPLUX_ENABLED, false, v -> v.equals("true") || v.equals("false") ? null : "valor no válido (true o false)"),
            def(SettingKeys.PAGOPLUX_MODE, false, v -> v.equals("sandbox") || v.equals("prod") ? null : "modo no válido (sandbox o prod)"),
            def(SettingKeys.PAGOPLUX_ESTABLISHMENT_EMAIL, false, v -> EMAIL.matcher(v).matches() ? null : "dirección de correo no válida (sin nombre ni separadores)"),
            def(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME, false, SettingRegistry::establishmentName),
            def(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_ID, false, v -> PAGOPLUX_CLIENT_ID.matcher(v).matches() ? null : "usuario del webhook no válido (hasta 128 caracteres imprimibles, sin espacios ni «:»)"),
            def(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET, true, v -> PAGOPLUX_CLIENT_SECRET.matcher(v).matches() ? null : "clave del webhook no válida (de 8 a 256 caracteres imprimibles, sin espacios)"),
            def(SettingKeys.ACCESSIBILITY_CONTACT_EMAIL, false, v -> EMAIL.matcher(v).matches() ? null : "dirección de correo no válida (sin nombre ni separadores)"),
            def(SettingKeys.AUTH_GOOGLE_CLIENT_ID, false, v -> OIDC_CLIENT_ID.matcher(v).matches() ? null : "client id no válido"),
            def(SettingKeys.AUTH_GOOGLE_CLIENT_SECRET, true, v -> OIDC_CLIENT_SECRET.matcher(v).matches() ? null : "client secret no válido"),
            def(SettingKeys.AUTH_MICROSOFT_CLIENT_ID, false, v -> OIDC_CLIENT_ID.matcher(v).matches() ? null : "client id no válido"),
            def(SettingKeys.AUTH_MICROSOFT_CLIENT_SECRET, true, v -> OIDC_CLIENT_SECRET.matcher(v).matches() ? null : "client secret no válido"),
            def(SettingKeys.AUTH_MICROSOFT_SECRET_EXPIRES_AT, false, SettingRegistry::isoDate));

    private static Map.Entry<String, Definition> def(String key, boolean secret, Function<String, String> validator) {
        return Map.entry(key, new Definition(key, secret, validator));
    }

    private SettingRegistry() { }

    static Definition require(String key) {
        Definition d = DEFINITIONS.get(key);
        if (d == null) throw new DomainException(ErrorCode.VALIDATION, "unknown setting: " + key);
        return d;
    }

    private static String isoDate(String v) {
        try {
            java.time.LocalDate.parse(v);
            return null;
        } catch (java.time.format.DateTimeParseException e) {
            return "fecha no válida (AAAA-MM-DD)";
        }
    }

    private static String bytes(String v) {
        try {
            long n = Long.parseLong(v.trim());
            return n > 0 && n <= MAX_BYTES ? null : "debe estar entre 1 y " + MAX_BYTES + " bytes";
        } catch (NumberFormatException e) {
            return "debe ser un número entero de bytes";
        }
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

    /** Sender display name: up to 100 characters and no control characters (prevents header injection). */
    private static String displayName(String v) { return displayName(v, MAX_DISPLAY_NAME); }

    private static String displayName(String v, int max) {
        if (v.length() > max) return "debe tener como máximo " + max + " caracteres";
        if (v.chars().anyMatch(Character::isISOControl)) return "no debe contener caracteres de control";
        return null;
    }

    /**
     * PagoPlux establishment name: the rules of {@link #displayName(String, int)} and, in addition, at least one letter or digit. It
     * travels sanitized to Paybox (without {@code & = { } < >}): one made only of those signs ({@code &&&}) would leave nothing to show. The sanitizing and
     * its cap belong to the PagoPlux module, which this one cannot use; here the minimum is required so that it does not end up empty.
     */
    private static String establishmentName(String v) {
        String error = displayName(v, MAX_ESTABLISHMENT_NAME);
        if (error != null) return error;
        return v.codePoints().anyMatch(Character::isLetterOrDigit) ? null : "debe tener al menos una letra o un dígito";
    }

    /** Integer within [min, max]. */
    private static Function<String, String> range(long min, long max) {
        return v -> {
            try {
                long n = Long.parseLong(v.trim());
                return n >= min && n <= max ? null : "debe estar entre " + min + " y " + max;
            } catch (NumberFormatException e) {
                return "debe ser un número entero";
            }
        };
    }

    /** Base of an API: https (http only on loopback), without credentials or parameters; the path is admitted (e.g. /v1/openai). */
    private static String apiBaseUrl(String v) {
        URI u = parse(v);
        if (u == null || u.getHost() == null) return "URL no válida";
        if (u.getUserInfo() != null) return "no debe incluir credenciales";
        boolean loopback = "localhost".equalsIgnoreCase(u.getHost()) || "127.0.0.1".equals(u.getHost());
        boolean ok = "https".equals(u.getScheme()) || ("http".equals(u.getScheme()) && loopback);
        if (!ok) return "debe ser https (http solo para localhost)";
        if (u.getRawQuery() != null) return "no debe incluir parámetros";
        return null;
    }

    /** https:// or mailto: («Contactar ventas» button of the landing page). */
    private static String contactUrl(String v) {
        if (v.startsWith("mailto:")) return EMAIL.matcher(v.substring(7)).matches() ? null : "dirección de correo no válida";
        try {
            java.net.URI u = java.net.URI.create(v);
            return "https".equals(u.getScheme()) && u.getHost() != null ? null : "debe ser https:// o mailto:";
        } catch (IllegalArgumentException e) {
            return "URL no válida";
        }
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
