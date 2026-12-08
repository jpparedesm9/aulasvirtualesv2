package cloud.aulasvirtuales.lms.settings;

import java.util.List;

/**
 * Class: SettingKeys
 *
 * Keys of the hot-editable platform settings, grouped by integration (R2 storage, material quotas, Bunny,
 * video service, AI, mail, PayPal, payments, PagoPlux, RealtimeKit, accessibility and SSO). Each group has a list
 * (e.g. {@link #STORAGE}) with all its keys. A new key must also be registered in {@code SettingRegistry}, which decides whether it is
 * secret and how it is validated: {@code PlatformSettings} rejects keys that are not there.
 */
public final class SettingKeys {
    public static final String STORAGE_ENDPOINT = "storage.r2.endpoint";
    public static final String STORAGE_REGION = "storage.r2.region";
    public static final String STORAGE_BUCKET = "storage.r2.bucket";
    public static final String STORAGE_ACCESS_KEY = "storage.r2.access_key";
    public static final String STORAGE_SECRET_KEY = "storage.r2.secret_key";
    public static final String STORAGE_PUBLIC_BASE_URL = "storage.r2.public_base_url";
    // "on"/"off". The key names keep the historical "r2" prefix: the settings cipher authenticates with the key name.
    public static final String STORAGE_PATH_STYLE = "storage.r2.path_style";
    public static final String STORAGE_CONDITIONAL_PUT = "storage.r2.conditional_put";   // detected by the capability probe on save

    public static final List<String> STORAGE = List.of(STORAGE_ENDPOINT, STORAGE_REGION, STORAGE_BUCKET,
            STORAGE_ACCESS_KEY, STORAGE_SECRET_KEY, STORAGE_PUBLIC_BASE_URL, STORAGE_PATH_STYLE, STORAGE_CONDITIONAL_PUT);

    // Default quotas for course material (bytes).
    public static final String MATERIAL_DEFAULT_FILE_BYTES_LIMIT = "material.default.file_bytes_limit";
    public static final String MATERIAL_DEFAULT_MAX_FILE_BYTES = "material.default.max_file_bytes";
    public static final String MATERIAL_DEFAULT_VIDEO_BYTES_LIMIT = "material.default.video_bytes_limit";
    public static final String MATERIAL_DEFAULT_MAX_VIDEO_BYTES = "material.default.max_video_bytes";

    public static final List<String> MATERIAL_DEFAULTS = List.of(MATERIAL_DEFAULT_FILE_BYTES_LIMIT, MATERIAL_DEFAULT_MAX_FILE_BYTES,
            MATERIAL_DEFAULT_VIDEO_BYTES_LIMIT, MATERIAL_DEFAULT_MAX_VIDEO_BYTES);

    // Bunny Stream (material spec §5): one library for the whole platform.
    public static final String BUNNY_LIBRARY_ID = "media.bunny.library_id";
    public static final String BUNNY_API_KEY = "media.bunny.api_key";          // API AccessKey and TUS signature
    public static final String BUNNY_TOKEN_KEY = "media.bunny.token_key";      // player token authentication
    public static final String BUNNY_READONLY_KEY = "media.bunny.readonly_key"; // webhook HMAC secret
    public static final String BUNNY_CDN_HOST = "media.bunny.cdn_host";        // thumbnails

    public static final List<String> BUNNY = List.of(BUNNY_LIBRARY_ID, BUNNY_API_KEY, BUNNY_TOKEN_KEY, BUNNY_READONLY_KEY, BUNNY_CDN_HOST);

    // Own video provider VIDEO_SERVICE (spec 2026-10-27 §3.1): one service project for the whole platform.
    public static final String VIDEO_SERVICE_API_BASE_URL = "media.videoservice.api_base_url";           // gateway
    public static final String VIDEO_SERVICE_DELIVERY_BASE_URL = "media.videoservice.delivery_base_url"; // delivery (player and assets)
    public static final String VIDEO_SERVICE_PROJECT_ID = "media.videoservice.project_id";               // prj_..., goes in the tokens
    public static final String VIDEO_SERVICE_API_KEY = "media.videoservice.api_key";                     // project key vp_... (Bearer)
    public static final String VIDEO_SERVICE_PLAYBACK_SECRET = "media.videoservice.playback_secret";     // playback token signing
    public static final String VIDEO_SERVICE_WEBHOOK_SECRET = "media.videoservice.webhook_secret";       // webhook HMAC
    public static final String VIDEO_SERVICE_PROFILE = "media.videoservice.profile";                     // storage profile (optional)
    public static final String VIDEO_SERVICE_ANALYSIS = "media.videoservice.analysis";                   // on|off; absent = on
    public static final String VIDEO_SERVICE_ANALYSIS_LANGUAGE = "media.videoservice.analysis_language"; // speech language (optional)

    // Written by the connection itself (never typed): what the stored secrets correspond to and the webhook URL registered.
    public static final String VIDEO_SERVICE_SECRETS_VERSION = "media.videoservice.secrets_version";
    public static final String VIDEO_SERVICE_REGISTERED_WEBHOOK_URL = "media.videoservice.registered_webhook_url";

    public static final List<String> VIDEO_SERVICE = List.of(VIDEO_SERVICE_API_BASE_URL, VIDEO_SERVICE_DELIVERY_BASE_URL, VIDEO_SERVICE_PROJECT_ID,
            VIDEO_SERVICE_API_KEY, VIDEO_SERVICE_PLAYBACK_SECRET, VIDEO_SERVICE_WEBHOOK_SECRET, VIDEO_SERVICE_PROFILE, VIDEO_SERVICE_ANALYSIS,
            VIDEO_SERVICE_ANALYSIS_LANGUAGE, VIDEO_SERVICE_SECRETS_VERSION, VIDEO_SERVICE_REGISTERED_WEBHOOK_URL);

    // Documents service (spec 2026-12-04): same gateway and project as the video service, with its own key. The base URL is
    // VIDEO_SERVICE_API_BASE_URL; documents never writes any media.videoservice.* key.
    public static final String DOCUMENTS_API_KEY = "media.documents.api_key";               // project key vp_... (Bearer)
    public static final String DOCUMENTS_PROJECT_ID = "media.documents.project_id";         // prj_...
    public static final String DOCUMENTS_WEBHOOK_SECRET = "media.documents.webhook_secret"; // webhook HMAC
    public static final String DOCUMENTS_SECRETS_VERSION = "media.documents.secrets_version";
    public static final String DOCUMENTS_OCR = "media.documents.ocr";                       // on|off; absent = on
    public static final String DOCUMENTS_REGISTERED_WEBHOOK_URL = "media.documents.registered_webhook_url";

    public static final List<String> DOCUMENTS = List.of(DOCUMENTS_API_KEY, DOCUMENTS_PROJECT_ID, DOCUMENTS_WEBHOOK_SECRET,
            DOCUMENTS_SECRETS_VERSION, DOCUMENTS_OCR, DOCUMENTS_REGISTERED_WEBHOOK_URL);

    // AI module (spec 2026-10-10 §4): per-provider credentials and queue/cache parameters.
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

    // Outgoing mail (spec 2026-10-11 §4): swappable provider and sender.
    public static final String MAIL_PROVIDER = "mail.provider";
    public static final String MAIL_FROM_ADDRESS = "mail.from_address";
    public static final String MAIL_FROM_NAME = "mail.from_name";
    public static final String MAIL_REPLY_TO = "mail.reply_to";
    public static final String MAIL_BREVO_API_KEY = "mail.brevo.api_key";
    public static final String MAIL_CLOUDFLARE_ACCOUNT_ID = "mail.cloudflare.account_id";
    public static final String MAIL_CLOUDFLARE_API_TOKEN = "mail.cloudflare.api_token";

    public static final List<String> MAIL = List.of(MAIL_PROVIDER, MAIL_FROM_ADDRESS, MAIL_FROM_NAME, MAIL_REPLY_TO, MAIL_BREVO_API_KEY,
            MAIL_CLOUDFLARE_ACCOUNT_ID, MAIL_CLOUDFLARE_API_TOKEN);

    // ---- billing (billing spec A §4.1)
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
     * Platform-wide commission per sale, for plans without their own commission (ADR-0104: charged when selling, not when withdrawing). The
     * name is historical: it used to be the commission of each withdrawal ({@code billing.payout_fee_pct}; V31 renamed the row).
     */
    public static final String BILLING_WITHDRAWAL_COMMISSION_PCT = "billing.withdrawal_commission_pct";
    public static final String BILLING_WITHDRAWAL_MIN_CENTS = "billing.withdrawal_min_cents";
    /** Email of the superadmin who receives new withdrawal requests (optional). */
    public static final String BILLING_CONTACT_EMAIL = "billing.contact_email";
    public static final String BILLING_HOLD_DAYS = "billing.hold_days";
    /** Free months of annual payment (annual price = monthly x (12 - months)); 2 by default. Replaces the percentage discount (ADR-0101). */
    public static final String BILLING_ANNUAL_FREE_MONTHS = "billing.annual_free_months";
    /** Estimated processor fee when the PayPal event does not carry it: basis points of the gross (540 = 5.40 %) plus a fixed amount in cents. */
    public static final String BILLING_PROCESSOR_FEE_BP = "billing.processor_fee_bp";
    public static final String BILLING_PROCESSOR_FEE_FIXED_CENTS = "billing.processor_fee_fixed_cents";
    /** Estimated PagoPlux fee (the webhook event does not carry it): basis points of the gross plus a fixed amount in cents, and the VAT base ({@code BASE0|BASE12}; absent = BASE0). */
    public static final String BILLING_PAGOPLUX_FEE_BP = "billing.pagoplux_fee_bp";
    public static final String BILLING_PAGOPLUX_FEE_FIXED_CENTS = "billing.pagoplux_fee_fixed_cents";
    public static final String BILLING_PAGOPLUX_TAX_MODE = "billing.pagoplux_tax_mode";
    public static final List<String> BILLING = List.of(BILLING_ANNUAL_DISCOUNT_PCT, BILLING_GRACE_DAYS, BILLING_SALES_CONTACT_URL,
            BILLING_WITHDRAWAL_COMMISSION_PCT, BILLING_WITHDRAWAL_MIN_CENTS, BILLING_CONTACT_EMAIL, BILLING_HOLD_DAYS, BILLING_ANNUAL_FREE_MONTHS,
            BILLING_PROCESSOR_FEE_BP, BILLING_PROCESSOR_FEE_FIXED_CENTS, BILLING_PAGOPLUX_FEE_BP, BILLING_PAGOPLUX_FEE_FIXED_CENTS,
            BILLING_PAGOPLUX_TAX_MODE);

    // PagoPlux (spec 2026-11-18 §6): one establishment for the whole platform. The fees live in the payments group (BILLING_PAGOPLUX_*).
    public static final String PAGOPLUX_ENABLED = "pagoplux.enabled";                                 // true|false; absent = false
    public static final String PAGOPLUX_MODE = "pagoplux.mode";                                       // sandbox|prod; absent = sandbox
    public static final String PAGOPLUX_ESTABLISHMENT_EMAIL = "pagoplux.establishment_email";         // PayboxRemail
    public static final String PAGOPLUX_ESTABLISHMENT_NAME = "pagoplux.establishment_name";           // PayboxRename
    public static final String PAGOPLUX_WEBHOOK_CLIENT_ID = "pagoplux.webhook_client_id";             // webhook Basic Auth user
    public static final String PAGOPLUX_WEBHOOK_CLIENT_SECRET = "pagoplux.webhook_client_secret";     // webhook Basic Auth password (secret)
    public static final List<String> PAGOPLUX = List.of(PAGOPLUX_ENABLED, PAGOPLUX_MODE, PAGOPLUX_ESTABLISHMENT_EMAIL,
            PAGOPLUX_ESTABLISHMENT_NAME, PAGOPLUX_WEBHOOK_CLIENT_ID, PAGOPLUX_WEBHOOK_CLIENT_SECRET);

    // Online meetings with Cloudflare RealtimeKit (spec 2026-11-03 §6): one account/app for the whole platform.
    public static final String REALTIMEKIT_ACCOUNT_ID = "meetings.realtimekit.account_id";               // Cloudflare account (32 hex)
    public static final String REALTIMEKIT_APP_ID = "meetings.realtimekit.app_id";                       // RealtimeKit app (uuid)
    public static final String REALTIMEKIT_API_TOKEN = "meetings.realtimekit.api_token";                 // API Bearer (Realtime Admin)
    public static final String REALTIMEKIT_INBOX_BUCKET = "meetings.realtimekit.inbox_bucket";           // R2 bucket where recordings are uploaded
    public static final String REALTIMEKIT_INBOX_ACCESS_KEY = "meetings.realtimekit.inbox_access_key";   // the bucket's R2 credentials (sent to RealtimeKit)
    public static final String REALTIMEKIT_INBOX_SECRET_KEY = "meetings.realtimekit.inbox_secret_key";
    public static final String REALTIMEKIT_PRESET_HOST = "meetings.realtimekit.preset_host";             // empty = group_call_host
    public static final String REALTIMEKIT_PRESET_PARTICIPANT = "meetings.realtimekit.preset_participant"; // empty = group_call_participant

    public static final List<String> REALTIMEKIT = List.of(REALTIMEKIT_ACCOUNT_ID, REALTIMEKIT_APP_ID, REALTIMEKIT_API_TOKEN,
            REALTIMEKIT_INBOX_BUCKET, REALTIMEKIT_INBOX_ACCESS_KEY, REALTIMEKIT_INBOX_SECRET_KEY, REALTIMEKIT_PRESET_HOST,
            REALTIMEKIT_PRESET_PARTICIPANT);

    // Online meetings with Nexora (spec 2026-12-06): one tenant key for the whole platform. The base URL can stay empty (deployment default).
    public static final String NEXORA_API_KEY = "meetings.nexora.api_key";                 // tenant Bearer key (nx_..., secret)
    public static final String NEXORA_BASE_URL = "meetings.nexora.base_url";               // https://<Nexora host>; empty = app.calendar.nexora.default-base-url
    public static final String NEXORA_WEBHOOK_SECRET = "meetings.nexora.webhook_secret";   // HMAC secret returned by "connect" (secret)
    /** Which provider creates the rooms of new events: {@code REALTIMEKIT} or {@code NEXORA} (upper case). Absent = {@code REALTIMEKIT}. */
    public static final String MEETINGS_PROVIDER = "meetings.provider";

    public static final List<String> NEXORA = List.of(NEXORA_API_KEY, NEXORA_BASE_URL, NEXORA_WEBHOOK_SECRET, MEETINGS_PROVIDER);

    /** Contact email of the accessibility statement (spec Front A §7.2); without it the public page does not exist. */
    public static final String ACCESSIBILITY_CONTACT_EMAIL = "accessibility.contact_email";

    // Sign-in with Google and Microsoft (spec Front D): one OIDC app per provider for the whole platform.
    public static final String AUTH_GOOGLE_CLIENT_ID = "auth.google.client_id";
    public static final String AUTH_GOOGLE_CLIENT_SECRET = "auth.google.client_secret";
    public static final String AUTH_MICROSOFT_CLIENT_ID = "auth.microsoft.client_id";
    public static final String AUTH_MICROSOFT_CLIENT_SECRET = "auth.microsoft.client_secret";
    /** Expiry of the Microsoft secret (Entra ones expire, at most 24 months); ISO date {@code YYYY-MM-DD}. */
    public static final String AUTH_MICROSOFT_SECRET_EXPIRES_AT = "auth.microsoft.secret_expires_at";

    public static final List<String> AUTH_SSO = List.of(AUTH_GOOGLE_CLIENT_ID, AUTH_GOOGLE_CLIENT_SECRET, AUTH_MICROSOFT_CLIENT_ID,
            AUTH_MICROSOFT_CLIENT_SECRET, AUTH_MICROSOFT_SECRET_EXPIRES_AT);

    private SettingKeys() { }
}
