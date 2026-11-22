package cloud.aulasvirtuales.lms.settings;

import java.util.List;

/**
 * Class: SettingKeys
 *
 * Claves de los ajustes de plataforma editables en caliente, agrupadas por integración (almacenamiento R2, cuotas de material, Bunny,
 * servicio de vídeo, IA, correo, PayPal, cobros, PagoPlux, RealtimeKit, accesibilidad y SSO). Cada grupo tiene una lista
 * (p. ej. {@link #STORAGE}) con todas sus claves. Una clave nueva debe registrarse también en {@code SettingRegistry}, que decide si es
 * secreta y cómo se valida: {@code PlatformSettings} rechaza las claves que no estén allí.
 */
public final class SettingKeys {
    public static final String STORAGE_ENDPOINT = "storage.r2.endpoint";
    public static final String STORAGE_REGION = "storage.r2.region";
    public static final String STORAGE_BUCKET = "storage.r2.bucket";
    public static final String STORAGE_ACCESS_KEY = "storage.r2.access_key";
    public static final String STORAGE_SECRET_KEY = "storage.r2.secret_key";
    public static final String STORAGE_PUBLIC_BASE_URL = "storage.r2.public_base_url";

    public static final List<String> STORAGE = List.of(STORAGE_ENDPOINT, STORAGE_REGION, STORAGE_BUCKET,
            STORAGE_ACCESS_KEY, STORAGE_SECRET_KEY, STORAGE_PUBLIC_BASE_URL);

    // Cuotas por defecto del material de curso (bytes).
    public static final String MATERIAL_DEFAULT_FILE_BYTES_LIMIT = "material.default.file_bytes_limit";
    public static final String MATERIAL_DEFAULT_MAX_FILE_BYTES = "material.default.max_file_bytes";
    public static final String MATERIAL_DEFAULT_VIDEO_BYTES_LIMIT = "material.default.video_bytes_limit";
    public static final String MATERIAL_DEFAULT_MAX_VIDEO_BYTES = "material.default.max_video_bytes";

    public static final List<String> MATERIAL_DEFAULTS = List.of(MATERIAL_DEFAULT_FILE_BYTES_LIMIT, MATERIAL_DEFAULT_MAX_FILE_BYTES,
            MATERIAL_DEFAULT_VIDEO_BYTES_LIMIT, MATERIAL_DEFAULT_MAX_VIDEO_BYTES);

    // Bunny Stream (spec de material §5): una biblioteca para toda la plataforma.
    public static final String BUNNY_LIBRARY_ID = "media.bunny.library_id";
    public static final String BUNNY_API_KEY = "media.bunny.api_key";          // AccessKey de la API y firma TUS
    public static final String BUNNY_TOKEN_KEY = "media.bunny.token_key";      // autenticación por token del reproductor
    public static final String BUNNY_READONLY_KEY = "media.bunny.readonly_key"; // secreto del HMAC del webhook
    public static final String BUNNY_CDN_HOST = "media.bunny.cdn_host";        // miniaturas

    public static final List<String> BUNNY = List.of(BUNNY_LIBRARY_ID, BUNNY_API_KEY, BUNNY_TOKEN_KEY, BUNNY_READONLY_KEY, BUNNY_CDN_HOST);

    // Proveedor de vídeo propio VIDEO_SERVICE (spec 2026-10-27 §3.1): un proyecto del servicio para toda la plataforma.
    public static final String VIDEO_SERVICE_API_BASE_URL = "media.videoservice.api_base_url";           // gateway
    public static final String VIDEO_SERVICE_DELIVERY_BASE_URL = "media.videoservice.delivery_base_url"; // entrega (reproductor y assets)
    public static final String VIDEO_SERVICE_PROJECT_ID = "media.videoservice.project_id";               // prj_…, va en los tokens
    public static final String VIDEO_SERVICE_API_KEY = "media.videoservice.api_key";                     // clave de proyecto vp_… (Bearer)
    public static final String VIDEO_SERVICE_PLAYBACK_SECRET = "media.videoservice.playback_secret";     // firma de tokens de reproducción
    public static final String VIDEO_SERVICE_WEBHOOK_SECRET = "media.videoservice.webhook_secret";       // HMAC de webhooks
    public static final String VIDEO_SERVICE_PROFILE = "media.videoservice.profile";                     // perfil de almacenamiento (opcional)
    public static final String VIDEO_SERVICE_ANALYSIS = "media.videoservice.analysis";                   // on|off; ausente = on
    public static final String VIDEO_SERVICE_ANALYSIS_LANGUAGE = "media.videoservice.analysis_language"; // idioma del habla (opcional)

    public static final List<String> VIDEO_SERVICE = List.of(VIDEO_SERVICE_API_BASE_URL, VIDEO_SERVICE_DELIVERY_BASE_URL, VIDEO_SERVICE_PROJECT_ID,
            VIDEO_SERVICE_API_KEY, VIDEO_SERVICE_PLAYBACK_SECRET, VIDEO_SERVICE_WEBHOOK_SECRET, VIDEO_SERVICE_PROFILE, VIDEO_SERVICE_ANALYSIS,
            VIDEO_SERVICE_ANALYSIS_LANGUAGE);

    // Módulo de IA (spec 2026-10-10 §4): credenciales por proveedor y parámetros de cola/caché.
    public static final String AI_BEDROCK_REGION = "ai.bedrock.region";
    public static final String AI_BEDROCK_ACCESS_KEY = "ai.bedrock.access_key";
    public static final String AI_BEDROCK_SECRET_KEY = "ai.bedrock.secret_key";
    public static final String AI_DEEPINFRA_API_KEY = "ai.deepinfra.api_key";
    public static final String AI_DEEPINFRA_BASE_URL = "ai.deepinfra.base_url";
    public static final String AI_ANTHROPIC_API_KEY = "ai.anthropic.api_key";
    public static final String AI_ANTHROPIC_BASE_URL = "ai.anthropic.base_url";
    public static final String AI_QUEUE_MAX_WAIT_MS = "ai.queue.max_wait_ms";
    public static final String AI_QUEUE_FALLBACK_WAIT_MS = "ai.queue.fallback_wait_ms";
    public static final String AI_CACHE_CHAT_TTL_HOURS = "ai.cache.chat_ttl_hours";
    public static final String AI_CACHE_EMBEDDING_TTL_DAYS = "ai.cache.embedding_ttl_days";
    public static final String AI_PROVIDER_TIMEOUT_MS = "ai.provider.timeout_ms";
    public static final String AI_RETRY_FAST_FAIL_MS = "ai.retry.fast_fail_ms";

    public static final List<String> AI = List.of(AI_BEDROCK_REGION, AI_BEDROCK_ACCESS_KEY, AI_BEDROCK_SECRET_KEY, AI_DEEPINFRA_API_KEY,
            AI_DEEPINFRA_BASE_URL, AI_ANTHROPIC_API_KEY, AI_ANTHROPIC_BASE_URL, AI_QUEUE_MAX_WAIT_MS, AI_QUEUE_FALLBACK_WAIT_MS, AI_CACHE_CHAT_TTL_HOURS, AI_CACHE_EMBEDDING_TTL_DAYS,
            AI_PROVIDER_TIMEOUT_MS, AI_RETRY_FAST_FAIL_MS);

    // Correo saliente (spec 2026-10-11 §4): proveedor intercambiable y remitente.
    public static final String MAIL_PROVIDER = "mail.provider";
    public static final String MAIL_FROM_ADDRESS = "mail.from_address";
    public static final String MAIL_FROM_NAME = "mail.from_name";
    public static final String MAIL_REPLY_TO = "mail.reply_to";
    public static final String MAIL_BREVO_API_KEY = "mail.brevo.api_key";
    public static final String MAIL_CLOUDFLARE_ACCOUNT_ID = "mail.cloudflare.account_id";
    public static final String MAIL_CLOUDFLARE_API_TOKEN = "mail.cloudflare.api_token";

    public static final List<String> MAIL = List.of(MAIL_PROVIDER, MAIL_FROM_ADDRESS, MAIL_FROM_NAME, MAIL_REPLY_TO, MAIL_BREVO_API_KEY,
            MAIL_CLOUDFLARE_ACCOUNT_ID, MAIL_CLOUDFLARE_API_TOKEN);

    // ---- cobros (spec cobros A §4.1)
    public static final String PAYPAL_MODE = "paypal.mode";
    public static final String PAYPAL_CLIENT_ID = "paypal.client_id";
    public static final String PAYPAL_CLIENT_SECRET = "paypal.client_secret";
    public static final String PAYPAL_WEBHOOK_ID = "paypal.webhook_id";
    public static final String PAYPAL_PRODUCT_ID = "paypal.product_id";
    public static final List<String> PAYPAL = List.of(PAYPAL_MODE, PAYPAL_CLIENT_ID, PAYPAL_CLIENT_SECRET, PAYPAL_WEBHOOK_ID, PAYPAL_PRODUCT_ID);

    public static final String BILLING_ANNUAL_DISCOUNT_PCT = "billing.annual_discount_pct";
    public static final String BILLING_GRACE_DAYS = "billing.grace_days";
    public static final String BILLING_SALES_CONTACT_URL = "billing.sales_contact_url";
    /**
     * Comisión global de la plataforma por venta, para los planes sin comisión propia (ADR-0104: se cobra al vender, no al retirar). El
     * nombre es histórico: antes era la comisión de cada retiro ({@code billing.payout_fee_pct}; V31 renombró la fila).
     */
    public static final String BILLING_WITHDRAWAL_COMMISSION_PCT = "billing.withdrawal_commission_pct";
    public static final String BILLING_WITHDRAWAL_MIN_CENTS = "billing.withdrawal_min_cents";
    /** Correo del superadmin que recibe las solicitudes de retiro nuevas (opcional). */
    public static final String BILLING_CONTACT_EMAIL = "billing.contact_email";
    public static final String BILLING_HOLD_DAYS = "billing.hold_days";
    /** Meses gratis del pago anual (precio anual = mensual × (12 − meses)); 2 por defecto. Sustituye al descuento porcentual (ADR-0101). */
    public static final String BILLING_ANNUAL_FREE_MONTHS = "billing.annual_free_months";
    /** Tarifa estimada del procesador cuando el evento de PayPal no la trae: puntos básicos del bruto (540 = 5,40 %) más un fijo en centavos. */
    public static final String BILLING_PROCESSOR_FEE_BP = "billing.processor_fee_bp";
    public static final String BILLING_PROCESSOR_FEE_FIXED_CENTS = "billing.processor_fee_fixed_cents";
    /** Tarifa estimada de PagoPlux (el evento del webhook no la trae): puntos básicos del bruto más un fijo en centavos, y la base del IVA ({@code BASE0|BASE12}; ausente = BASE0). */
    public static final String BILLING_PAGOPLUX_FEE_BP = "billing.pagoplux_fee_bp";
    public static final String BILLING_PAGOPLUX_FEE_FIXED_CENTS = "billing.pagoplux_fee_fixed_cents";
    public static final String BILLING_PAGOPLUX_TAX_MODE = "billing.pagoplux_tax_mode";
    public static final List<String> BILLING = List.of(BILLING_ANNUAL_DISCOUNT_PCT, BILLING_GRACE_DAYS, BILLING_SALES_CONTACT_URL,
            BILLING_WITHDRAWAL_COMMISSION_PCT, BILLING_WITHDRAWAL_MIN_CENTS, BILLING_CONTACT_EMAIL, BILLING_HOLD_DAYS, BILLING_ANNUAL_FREE_MONTHS,
            BILLING_PROCESSOR_FEE_BP, BILLING_PROCESSOR_FEE_FIXED_CENTS, BILLING_PAGOPLUX_FEE_BP, BILLING_PAGOPLUX_FEE_FIXED_CENTS,
            BILLING_PAGOPLUX_TAX_MODE);

    // PagoPlux (spec 2026-11-18 §6): un establecimiento para toda la plataforma. Las tarifas viven en el grupo de cobros (BILLING_PAGOPLUX_*).
    public static final String PAGOPLUX_ENABLED = "pagoplux.enabled";                                 // true|false; ausente = false
    public static final String PAGOPLUX_MODE = "pagoplux.mode";                                       // sandbox|prod; ausente = sandbox
    public static final String PAGOPLUX_ESTABLISHMENT_EMAIL = "pagoplux.establishment_email";         // PayboxRemail
    public static final String PAGOPLUX_ESTABLISHMENT_NAME = "pagoplux.establishment_name";           // PayboxRename
    public static final String PAGOPLUX_WEBHOOK_CLIENT_ID = "pagoplux.webhook_client_id";             // usuario del Basic Auth del webhook
    public static final String PAGOPLUX_WEBHOOK_CLIENT_SECRET = "pagoplux.webhook_client_secret";     // clave del Basic Auth del webhook (secreta)
    public static final List<String> PAGOPLUX = List.of(PAGOPLUX_ENABLED, PAGOPLUX_MODE, PAGOPLUX_ESTABLISHMENT_EMAIL,
            PAGOPLUX_ESTABLISHMENT_NAME, PAGOPLUX_WEBHOOK_CLIENT_ID, PAGOPLUX_WEBHOOK_CLIENT_SECRET);

    // Reuniones en línea con Cloudflare RealtimeKit (spec 2026-11-03 §6): una cuenta/app para toda la plataforma.
    public static final String REALTIMEKIT_ACCOUNT_ID = "meetings.realtimekit.account_id";               // cuenta de Cloudflare (32 hex)
    public static final String REALTIMEKIT_APP_ID = "meetings.realtimekit.app_id";                       // app de RealtimeKit (uuid)
    public static final String REALTIMEKIT_API_TOKEN = "meetings.realtimekit.api_token";                 // Bearer de la API (Realtime Admin)
    public static final String REALTIMEKIT_INBOX_BUCKET = "meetings.realtimekit.inbox_bucket";           // bandeja R2 donde se suben las grabaciones
    public static final String REALTIMEKIT_INBOX_ACCESS_KEY = "meetings.realtimekit.inbox_access_key";   // credenciales R2 de la bandeja (se envían a RealtimeKit)
    public static final String REALTIMEKIT_INBOX_SECRET_KEY = "meetings.realtimekit.inbox_secret_key";
    public static final String REALTIMEKIT_PRESET_HOST = "meetings.realtimekit.preset_host";             // vacío = group_call_host
    public static final String REALTIMEKIT_PRESET_PARTICIPANT = "meetings.realtimekit.preset_participant"; // vacío = group_call_participant

    public static final List<String> REALTIMEKIT = List.of(REALTIMEKIT_ACCOUNT_ID, REALTIMEKIT_APP_ID, REALTIMEKIT_API_TOKEN,
            REALTIMEKIT_INBOX_BUCKET, REALTIMEKIT_INBOX_ACCESS_KEY, REALTIMEKIT_INBOX_SECRET_KEY, REALTIMEKIT_PRESET_HOST,
            REALTIMEKIT_PRESET_PARTICIPANT);

    /** Correo de contacto de la declaración de accesibilidad (spec Frente A §7.2); sin él la página pública no existe. */
    public static final String ACCESSIBILITY_CONTACT_EMAIL = "accessibility.contact_email";

    // Inicio de sesión con Google y Microsoft (spec Frente D): una app OIDC de cada proveedor para toda la plataforma.
    public static final String AUTH_GOOGLE_CLIENT_ID = "auth.google.client_id";
    public static final String AUTH_GOOGLE_CLIENT_SECRET = "auth.google.client_secret";
    public static final String AUTH_MICROSOFT_CLIENT_ID = "auth.microsoft.client_id";
    public static final String AUTH_MICROSOFT_CLIENT_SECRET = "auth.microsoft.client_secret";
    /** Vencimiento del secreto de Microsoft (los de Entra caducan, máximo 24 meses); fecha ISO {@code YYYY-MM-DD}. */
    public static final String AUTH_MICROSOFT_SECRET_EXPIRES_AT = "auth.microsoft.secret_expires_at";

    public static final List<String> AUTH_SSO = List.of(AUTH_GOOGLE_CLIENT_ID, AUTH_GOOGLE_CLIENT_SECRET, AUTH_MICROSOFT_CLIENT_ID,
            AUTH_MICROSOFT_CLIENT_SECRET, AUTH_MICROSOFT_SECRET_EXPIRES_AT);

    private SettingKeys() { }
}
