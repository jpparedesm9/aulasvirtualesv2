package cloud.aulasvirtuales.lms.settings.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import java.util.List;
import org.junit.jupiter.api.Test;

class SettingRegistryTest {

    private static String err(String key, String value) {
        return SettingRegistry.require(key).validator().apply(value);
    }

    @Test
    void secretsAreMarkedAsSuch() {
        assertThat(SettingRegistry.require(SettingKeys.STORAGE_ACCESS_KEY).secret()).isTrue();
        assertThat(SettingRegistry.require(SettingKeys.STORAGE_SECRET_KEY).secret()).isTrue();
        assertThat(SettingRegistry.require(SettingKeys.STORAGE_BUCKET).secret()).isFalse();
    }

    @Test
    void endpointMustBeHttpsOrLoopbackHttp() {
        assertThat(err(SettingKeys.STORAGE_ENDPOINT, "https://abc123.r2.cloudflarestorage.com")).isNull();
        assertThat(err(SettingKeys.STORAGE_ENDPOINT, "http://localhost:9000")).isNull();
        assertThat(err(SettingKeys.STORAGE_ENDPOINT, "http://evil.example")).isNotNull();
        assertThat(err(SettingKeys.STORAGE_ENDPOINT, "https://x.example/path")).isNotNull();
        assertThat(err(SettingKeys.STORAGE_ENDPOINT, "not a url")).isNotNull();
    }

    @Test
    void endpointRejectsUserInfoAndTreatsLoopbackCaseInsensitively() {
        assertThat(err(SettingKeys.STORAGE_ENDPOINT, "https://user:pw@abc.r2.cloudflarestorage.com")).isNotNull();
        assertThat(err(SettingKeys.STORAGE_ENDPOINT, "http://LOCALHOST:9000")).isNull();
    }

    @Test
    void bucketAndRegionFollowS3Rules() {
        assertThat(err(SettingKeys.STORAGE_BUCKET, "aulas-prod")).isNull();
        assertThat(err(SettingKeys.STORAGE_BUCKET, "Aulas_Prod")).isNotNull();
        assertThat(err(SettingKeys.STORAGE_BUCKET, "ab")).isNotNull();
        assertThat(err(SettingKeys.STORAGE_REGION, "auto")).isNull();
        assertThat(err(SettingKeys.STORAGE_REGION, "US East")).isNotNull();
    }

    @Test
    void credentialsRejectWhitespaceAndShortValues() {
        assertThat(err(SettingKeys.STORAGE_ACCESS_KEY, "AKIA1234567890")).isNull();
        assertThat(err(SettingKeys.STORAGE_ACCESS_KEY, "short")).isNotNull();
        assertThat(err(SettingKeys.STORAGE_SECRET_KEY, "has space inside value")).isNotNull();
    }

    @Test
    void publicBaseUrlMustBeHttps() {
        assertThat(err(SettingKeys.STORAGE_PUBLIC_BASE_URL, "https://s3.aulasvirtuales.cloud/aulas")).isNull();
        assertThat(err(SettingKeys.STORAGE_PUBLIC_BASE_URL, "http://s3.aulasvirtuales.cloud")).isNotNull();
    }

    @Test
    void storagePathStyleAndConditionalPutAcceptOnlyOnOrOff() {
        assertThat(SettingKeys.STORAGE).contains(SettingKeys.STORAGE_PATH_STYLE, SettingKeys.STORAGE_CONDITIONAL_PUT);
        for (String key : List.of(SettingKeys.STORAGE_PATH_STYLE, SettingKeys.STORAGE_CONDITIONAL_PUT)) {
            assertThat(SettingRegistry.require(key).secret()).isFalse();
            assertThat(err(key, "on")).isNull();
            assertThat(err(key, "off")).isNull();
            assertThat(err(key, "true")).isNotNull();
            assertThat(err(key, "ON")).isNotNull();
            assertThat(err(key, "1")).isNotNull();
        }
    }

    @Test
    void materialDefaultsArePositiveByteCounts() {
        for (String key : SettingKeys.MATERIAL_DEFAULTS) {
            assertThat(SettingRegistry.require(key).secret()).isFalse();
            assertThat(err(key, "209715200")).isNull();
            assertThat(err(key, " 5368709120 ")).isNull();
            assertThat(err(key, "0")).isNotNull();
            assertThat(err(key, "-1")).isNotNull();
            assertThat(err(key, "1.5")).isNotNull();
            assertThat(err(key, "mucho")).isNotNull();
            assertThat(err(key, "9999999999999999999")).isNotNull();
            assertThat(err(key, "1125899906842624")).isNull();      // 2^50
            assertThat(err(key, "1125899906842625")).isNotNull();   // 2^50 + 1
        }
        assertThat(SettingRegistry.require(SettingKeys.STORAGE_BUCKET).secret()).isFalse();
    }

    @Test
    void bunnyKeysAreRegisteredWithTheirSecrecy() {
        assertThat(SettingKeys.BUNNY).containsExactly(SettingKeys.BUNNY_LIBRARY_ID, SettingKeys.BUNNY_API_KEY, SettingKeys.BUNNY_TOKEN_KEY,
                SettingKeys.BUNNY_READONLY_KEY, SettingKeys.BUNNY_CDN_HOST);
        assertThat(SettingRegistry.require(SettingKeys.BUNNY_API_KEY).secret()).isTrue();
        assertThat(SettingRegistry.require(SettingKeys.BUNNY_TOKEN_KEY).secret()).isTrue();
        assertThat(SettingRegistry.require(SettingKeys.BUNNY_READONLY_KEY).secret()).isTrue();
        assertThat(SettingRegistry.require(SettingKeys.BUNNY_LIBRARY_ID).secret()).isFalse();
        assertThat(SettingRegistry.require(SettingKeys.BUNNY_CDN_HOST).secret()).isFalse();
    }

    @Test
    void bunnyValuesAreValidated() {
        assertThat(err(SettingKeys.BUNNY_LIBRARY_ID, "12345")).isNull();
        assertThat(err(SettingKeys.BUNNY_LIBRARY_ID, "12a45")).isNotNull();
        assertThat(err(SettingKeys.BUNNY_LIBRARY_ID, "1234567890123")).isNotNull();
        assertThat(err(SettingKeys.BUNNY_API_KEY, "abcd-1234-efgh")).isNull();
        assertThat(err(SettingKeys.BUNNY_API_KEY, "corta")).isNotNull();
        assertThat(err(SettingKeys.BUNNY_TOKEN_KEY, "con espacio dentro")).isNotNull();
        assertThat(err(SettingKeys.BUNNY_CDN_HOST, "vz-1234abcd-567.b-cdn.net")).isNull();
        assertThat(err(SettingKeys.BUNNY_CDN_HOST, "https://vz-1.b-cdn.net")).isNotNull();
        assertThat(err(SettingKeys.BUNNY_CDN_HOST, "vz-1.b-cdn.net/ruta")).isNotNull();
        assertThat(err(SettingKeys.BUNNY_CDN_HOST, "localhost")).isNotNull();
        assertThat(err(SettingKeys.BUNNY_READONLY_KEY, "corta")).isNotNull();
        assertThat(err(SettingKeys.BUNNY_READONLY_KEY, "con espacio dentro")).isNotNull();
        assertThat(err(SettingKeys.BUNNY_READONLY_KEY, "readonly-key-1234")).isNull();
        assertThat(err(SettingKeys.BUNNY_CDN_HOST, "VZ-1.b-cdn.net")).isNotNull();
        assertThat(err(SettingKeys.BUNNY_CDN_HOST, "vz-1.b-cdn.net:443")).isNotNull();
        assertThat(err(SettingKeys.BUNNY_CDN_HOST, "vz-1.b-cdn.net ")).isNotNull();
        assertThat(err(SettingKeys.BUNNY_CDN_HOST, "192.168.1.10")).isNotNull();
        assertThat(err(SettingKeys.BUNNY_CDN_HOST, "1.2.3.4")).isNotNull();
        assertThat(err(SettingKeys.BUNNY_CDN_HOST, "1.2.3.4.example.com")).isNull();
    }

    @Test
    void videoServiceKeysAreRegisteredWithTheirSecrecy() {
        assertThat(SettingKeys.VIDEO_SERVICE).containsExactly(SettingKeys.VIDEO_SERVICE_API_BASE_URL, SettingKeys.VIDEO_SERVICE_DELIVERY_BASE_URL,
                SettingKeys.VIDEO_SERVICE_PROJECT_ID, SettingKeys.VIDEO_SERVICE_API_KEY, SettingKeys.VIDEO_SERVICE_PLAYBACK_SECRET,
                SettingKeys.VIDEO_SERVICE_WEBHOOK_SECRET, SettingKeys.VIDEO_SERVICE_PROFILE, SettingKeys.VIDEO_SERVICE_ANALYSIS,
                SettingKeys.VIDEO_SERVICE_ANALYSIS_LANGUAGE, SettingKeys.VIDEO_SERVICE_SECRETS_VERSION,
                SettingKeys.VIDEO_SERVICE_REGISTERED_WEBHOOK_URL);
        assertThat(SettingKeys.VIDEO_SERVICE_API_KEY).isEqualTo("media.videoservice.api_key");
        for (String k : SettingKeys.VIDEO_SERVICE) {
            boolean secret = k.endsWith(".api_key") || k.endsWith(".playback_secret") || k.endsWith(".webhook_secret");
            assertThat(SettingRegistry.require(k).secret()).as(k).isEqualTo(secret);
        }
    }

    @Test
    void videoServiceValuesAreValidated() {
        assertThat(err(SettingKeys.VIDEO_SERVICE_API_BASE_URL, "https://video-api.kiwikoders.com")).isNull();
        assertThat(err(SettingKeys.VIDEO_SERVICE_API_BASE_URL, "http://localhost:8787")).isNull();
        assertThat(err(SettingKeys.VIDEO_SERVICE_API_BASE_URL, "http://video-api.kiwikoders.com")).isNotNull();
        assertThat(err(SettingKeys.VIDEO_SERVICE_DELIVERY_BASE_URL, "https://video.kiwikoders.com")).isNull();
        assertThat(err(SettingKeys.VIDEO_SERVICE_DELIVERY_BASE_URL, "ftp://video.kiwikoders.com")).isNotNull();

        assertThat(err(SettingKeys.VIDEO_SERVICE_PROJECT_ID, "prj_01ARZ3NDEKTSV4RRFFQ69G5FAV")).isNull();
        assertThat(err(SettingKeys.VIDEO_SERVICE_PROJECT_ID, "prj_01ARZ3NDEKTSV4RRFFQ69G5FA")).isNotNull();   // 25
        assertThat(err(SettingKeys.VIDEO_SERVICE_PROJECT_ID, "prj_01ARZ3NDEKTSV4RRFFQ69G5FAVV")).isNotNull(); // 27
        assertThat(err(SettingKeys.VIDEO_SERVICE_PROJECT_ID, "prj_01ARZ3NDEKTSV4RRFFQ69G5FAI")).isNotNull();  // I is not Crockford
        assertThat(err(SettingKeys.VIDEO_SERVICE_PROJECT_ID, "vp_01ARZ3NDEKTSV4RRFFQ69G5FAV")).isNotNull();

        assertThat(err(SettingKeys.VIDEO_SERVICE_API_KEY, "vp_" + "a".repeat(20))).isNull();
        assertThat(err(SettingKeys.VIDEO_SERVICE_API_KEY, "vp_corta")).isNotNull();
        assertThat(err(SettingKeys.VIDEO_SERVICE_API_KEY, "xx_" + "a".repeat(20))).isNotNull();
        assertThat(err(SettingKeys.VIDEO_SERVICE_API_KEY, "vp_" + "a".repeat(10) + " " + "a".repeat(10))).isNotNull();

        assertThat(err(SettingKeys.VIDEO_SERVICE_PLAYBACK_SECRET, "0123456789abcdef".repeat(4))).isNull();
        assertThat(err(SettingKeys.VIDEO_SERVICE_PLAYBACK_SECRET, "0123456789ABCDEF".repeat(4))).isNotNull();
        assertThat(err(SettingKeys.VIDEO_SERVICE_PLAYBACK_SECRET, "0123456789abcdef".repeat(3))).isNotNull();

        assertThat(err(SettingKeys.VIDEO_SERVICE_WEBHOOK_SECRET, "a".repeat(32))).isNull();
        assertThat(err(SettingKeys.VIDEO_SERVICE_WEBHOOK_SECRET, "a".repeat(31))).isNotNull();
        assertThat(err(SettingKeys.VIDEO_SERVICE_WEBHOOK_SECRET, "a".repeat(31) + "!")).isNotNull();

        assertThat(err(SettingKeys.VIDEO_SERVICE_PROFILE, "perfil principal")).isNull();
        assertThat(err(SettingKeys.VIDEO_SERVICE_PROFILE, "a".repeat(101))).isNotNull();
        assertThat(err(SettingKeys.VIDEO_SERVICE_PROFILE, "con\nsalto")).isNotNull();

        assertThat(err(SettingKeys.VIDEO_SERVICE_ANALYSIS, "on")).isNull();
        assertThat(err(SettingKeys.VIDEO_SERVICE_ANALYSIS, "off")).isNull();
        assertThat(err(SettingKeys.VIDEO_SERVICE_ANALYSIS, "ON")).isNotNull();
        assertThat(err(SettingKeys.VIDEO_SERVICE_ANALYSIS, "true")).isNotNull();

        assertThat(err(SettingKeys.VIDEO_SERVICE_ANALYSIS_LANGUAGE, "es")).isNull();
        assertThat(err(SettingKeys.VIDEO_SERVICE_ANALYSIS_LANGUAGE, "pt-BR")).isNull();
        assertThat(err(SettingKeys.VIDEO_SERVICE_ANALYSIS_LANGUAGE, "PT")).isNotNull();
        assertThat(err(SettingKeys.VIDEO_SERVICE_ANALYSIS_LANGUAGE, "p")).isNotNull();
    }

    @Test
    void videoQuotaDefaultsArePartOfTheMaterialDefaults() {
        assertThat(SettingKeys.MATERIAL_DEFAULTS).contains(SettingKeys.MATERIAL_DEFAULT_VIDEO_BYTES_LIMIT, SettingKeys.MATERIAL_DEFAULT_MAX_VIDEO_BYTES);
        assertThat(err(SettingKeys.MATERIAL_DEFAULT_VIDEO_BYTES_LIMIT, "53687091200")).isNull();
        assertThat(err(SettingKeys.MATERIAL_DEFAULT_MAX_VIDEO_BYTES, "0")).isNotNull();
    }

    @Test
    void registryMarksSecrets() {
        assertThat(SettingKeys.REALTIMEKIT).hasSize(8).allMatch(k -> k.startsWith("meetings.realtimekit."));
        assertThat(SettingRegistry.require(SettingKeys.REALTIMEKIT_API_TOKEN).secret()).isTrue();
        assertThat(SettingRegistry.require(SettingKeys.REALTIMEKIT_INBOX_ACCESS_KEY).secret()).isTrue();
        assertThat(SettingRegistry.require(SettingKeys.REALTIMEKIT_INBOX_SECRET_KEY).secret()).isTrue();
        assertThat(SettingRegistry.require(SettingKeys.REALTIMEKIT_ACCOUNT_ID).secret()).isFalse();
        assertThat(SettingRegistry.require(SettingKeys.REALTIMEKIT_APP_ID).secret()).isFalse();
        assertThat(SettingRegistry.require(SettingKeys.REALTIMEKIT_INBOX_BUCKET).secret()).isFalse();
        assertThat(SettingRegistry.require(SettingKeys.REALTIMEKIT_PRESET_HOST).secret()).isFalse();
        assertThat(SettingRegistry.require(SettingKeys.REALTIMEKIT_PRESET_PARTICIPANT).secret()).isFalse();
    }

    @Test
    void realtimeKitSettingsAreValidated() {
        assertThat(err(SettingKeys.REALTIMEKIT_ACCOUNT_ID, "0123456789abcdef0123456789ABCDEF")).isNull();
        assertThat(err(SettingKeys.REALTIMEKIT_ACCOUNT_ID, "0123456789abcdef")).isNotNull();
        assertThat(err(SettingKeys.REALTIMEKIT_ACCOUNT_ID, "zzzz456789abcdef0123456789abcdef")).isNotNull();
        assertThat(err(SettingKeys.REALTIMEKIT_APP_ID, "11111111-2222-3333-4444-555555555555")).isNull();
        assertThat(err(SettingKeys.REALTIMEKIT_APP_ID, "no-es-un-uuid")).isNotNull();
        assertThat(err(SettingKeys.REALTIMEKIT_INBOX_BUCKET, "bandeja-aulas")).isNull();
        assertThat(err(SettingKeys.REALTIMEKIT_INBOX_BUCKET, "Bandeja_Aulas")).isNotNull();
        assertThat(err(SettingKeys.REALTIMEKIT_INBOX_BUCKET, "-bandeja")).isNotNull();
        assertThat(err(SettingKeys.REALTIMEKIT_API_TOKEN, "tok_abc123")).isNull();
        assertThat(err(SettingKeys.REALTIMEKIT_API_TOKEN, "con espacio")).isNotNull();
        assertThat(err(SettingKeys.REALTIMEKIT_PRESET_HOST, "group_call_host")).isNull();
        assertThat(err(SettingKeys.REALTIMEKIT_PRESET_PARTICIPANT, "con espacio")).isNotNull();
    }

    @Test
    void nexoraSettingsAreRegisteredAndMarkedAsSecrets() {
        assertThat(SettingKeys.NEXORA).containsExactly("meetings.nexora.api_key", "meetings.nexora.base_url", "meetings.nexora.webhook_secret",
                "meetings.provider");
        assertThat(SettingRegistry.require(SettingKeys.NEXORA_API_KEY).secret()).isTrue();
        assertThat(SettingRegistry.require(SettingKeys.NEXORA_WEBHOOK_SECRET).secret()).isTrue();
        assertThat(SettingRegistry.require(SettingKeys.NEXORA_BASE_URL).secret()).isFalse();
        assertThat(SettingRegistry.require(SettingKeys.MEETINGS_PROVIDER).secret()).isFalse();
    }

    @Test
    void nexoraSettingsAreValidated() {
        assertThat(err(SettingKeys.NEXORA_API_KEY, "nx_abcDEF123456_-")).isNull();
        assertThat(err(SettingKeys.NEXORA_API_KEY, "abcDEF123456")).isNotNull();
        assertThat(err(SettingKeys.NEXORA_API_KEY, "nx_")).isNotNull();
        assertThat(err(SettingKeys.NEXORA_API_KEY, "nx_con espacio")).isNotNull();
        assertThat(err(SettingKeys.NEXORA_API_KEY, "nx_linea\nnueva")).isNotNull();
        assertThat(err(SettingKeys.NEXORA_BASE_URL, "https://nexora.example.com")).isNull();
        assertThat(err(SettingKeys.NEXORA_BASE_URL, "http://localhost:8794")).isNull();
        assertThat(err(SettingKeys.NEXORA_BASE_URL, "http://nexora.example.com")).isNotNull();
        assertThat(err(SettingKeys.NEXORA_BASE_URL, "https://user:pass@nexora.example.com")).isNotNull();
        assertThat(err(SettingKeys.NEXORA_BASE_URL, "nexora.example.com")).isNotNull();
        assertThat(err(SettingKeys.NEXORA_WEBHOOK_SECRET, "whsec-0123456789abcdef")).isNull();
        assertThat(err(SettingKeys.NEXORA_WEBHOOK_SECRET, "corto")).isNotNull();
        assertThat(err(SettingKeys.NEXORA_WEBHOOK_SECRET, "con espacio dentro del secreto")).isNotNull();
        assertThat(err(SettingKeys.MEETINGS_PROVIDER, "REALTIMEKIT")).isNull();
        assertThat(err(SettingKeys.MEETINGS_PROVIDER, "NEXORA")).isNull();
        assertThat(err(SettingKeys.MEETINGS_PROVIDER, "nexora")).isNotNull();
        assertThat(err(SettingKeys.MEETINGS_PROVIDER, "ZOOM")).isNotNull();
    }

    @Test
    void pagoPluxKeysAreRegistered() {
        assertThat(SettingKeys.PAGOPLUX).containsExactly("pagoplux.enabled", "pagoplux.mode", "pagoplux.establishment_email",
                "pagoplux.establishment_name", "pagoplux.webhook_client_id", "pagoplux.webhook_client_secret");
        assertThat(SettingKeys.BILLING_PAGOPLUX_FEE_BP).isEqualTo("billing.pagoplux_fee_bp");
        assertThat(SettingKeys.BILLING_PAGOPLUX_FEE_FIXED_CENTS).isEqualTo("billing.pagoplux_fee_fixed_cents");
        assertThat(SettingKeys.BILLING_PAGOPLUX_TAX_MODE).isEqualTo("billing.pagoplux_tax_mode");
        // the fees live in the payments group, not in PagoPlux's
        assertThat(SettingKeys.BILLING).contains(SettingKeys.BILLING_PAGOPLUX_FEE_BP, SettingKeys.BILLING_PAGOPLUX_FEE_FIXED_CENTS,
                SettingKeys.BILLING_PAGOPLUX_TAX_MODE);
        assertThat(SettingKeys.PAGOPLUX).doesNotContain(SettingKeys.BILLING_PAGOPLUX_FEE_BP, SettingKeys.BILLING_PAGOPLUX_FEE_FIXED_CENTS,
                SettingKeys.BILLING_PAGOPLUX_TAX_MODE);
        for (String k : SettingKeys.PAGOPLUX) assertThat(SettingRegistry.require(k).key()).isEqualTo(k);
        for (String k : List.of(SettingKeys.BILLING_PAGOPLUX_FEE_BP, SettingKeys.BILLING_PAGOPLUX_FEE_FIXED_CENTS,
                SettingKeys.BILLING_PAGOPLUX_TAX_MODE)) {
            assertThat(SettingRegistry.require(k).secret()).as(k).isFalse();
        }
    }

    @Test
    void pagoPluxWebhookSecretIsSecret() {
        assertThat(SettingRegistry.require(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET).secret()).isTrue();
        for (String k : SettingKeys.PAGOPLUX) {
            if (!k.equals(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET)) assertThat(SettingRegistry.require(k).secret()).as(k).isFalse();
        }
        assertThat(err(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET, "secreto-largo-1234")).isNull();
        assertThat(err(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET, "corto")).isNotNull();
        assertThat(err(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET, "con espacio dentro")).isNotNull();
        assertThat(err(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET, "a".repeat(257))).isNotNull();
    }

    @Test
    void pagoPluxModeRejectsLive() {
        assertThat(err(SettingKeys.PAGOPLUX_MODE, "sandbox")).isNull();
        assertThat(err(SettingKeys.PAGOPLUX_MODE, "prod")).isNull();
        assertThat(err(SettingKeys.PAGOPLUX_MODE, "live")).isNotNull();   // «live» is PayPal's
        assertThat(err(SettingKeys.PAGOPLUX_MODE, "PROD")).isNotNull();
        assertThat(err(SettingKeys.PAGOPLUX_MODE, "")).isNotNull();
    }

    @Test
    void pagoPluxTaxModeRejectsOther() {
        assertThat(err(SettingKeys.BILLING_PAGOPLUX_TAX_MODE, "BASE0")).isNull();
        assertThat(err(SettingKeys.BILLING_PAGOPLUX_TAX_MODE, "BASE12")).isNull();
        assertThat(err(SettingKeys.BILLING_PAGOPLUX_TAX_MODE, "BASE15")).isNotNull();
        assertThat(err(SettingKeys.BILLING_PAGOPLUX_TAX_MODE, "base0")).isNotNull();
        assertThat(err(SettingKeys.BILLING_PAGOPLUX_TAX_MODE, "IVA")).isNotNull();
        assertThat(err(SettingKeys.BILLING_PAGOPLUX_TAX_MODE, "0")).isNotNull();
    }

    @Test
    void pagoPluxFeeBpRange() {
        assertThat(err(SettingKeys.BILLING_PAGOPLUX_FEE_BP, "0")).isNull();
        assertThat(err(SettingKeys.BILLING_PAGOPLUX_FEE_BP, "400")).isNull();
        assertThat(err(SettingKeys.BILLING_PAGOPLUX_FEE_BP, "2000")).isNull();
        assertThat(err(SettingKeys.BILLING_PAGOPLUX_FEE_BP, "2001")).isNotNull();
        assertThat(err(SettingKeys.BILLING_PAGOPLUX_FEE_BP, "-1")).isNotNull();
        assertThat(err(SettingKeys.BILLING_PAGOPLUX_FEE_BP, "4,5")).isNotNull();
        assertThat(err(SettingKeys.BILLING_PAGOPLUX_FEE_BP, "mucho")).isNotNull();
        assertThat(err(SettingKeys.BILLING_PAGOPLUX_FEE_FIXED_CENTS, "0")).isNull();
        assertThat(err(SettingKeys.BILLING_PAGOPLUX_FEE_FIXED_CENTS, "500")).isNull();
        assertThat(err(SettingKeys.BILLING_PAGOPLUX_FEE_FIXED_CENTS, "501")).isNotNull();
        assertThat(err(SettingKeys.BILLING_PAGOPLUX_FEE_FIXED_CENTS, "-1")).isNotNull();
    }

    @Test
    void pagoPluxEnabledAndTextValuesAreValidated() {
        assertThat(err(SettingKeys.PAGOPLUX_ENABLED, "true")).isNull();
        assertThat(err(SettingKeys.PAGOPLUX_ENABLED, "false")).isNull();
        assertThat(err(SettingKeys.PAGOPLUX_ENABLED, "TRUE")).isNotNull();
        assertThat(err(SettingKeys.PAGOPLUX_ENABLED, "1")).isNotNull();
        assertThat(err(SettingKeys.PAGOPLUX_ENABLED, "on")).isNotNull();

        assertThat(err(SettingKeys.PAGOPLUX_ESTABLISHMENT_EMAIL, "cobros@aulas.example")).isNull();
        assertThat(err(SettingKeys.PAGOPLUX_ESTABLISHMENT_EMAIL, "Cobros <cobros@aulas.example>")).isNotNull();
        assertThat(err(SettingKeys.PAGOPLUX_ESTABLISHMENT_EMAIL, "sin-arroba")).isNotNull();

        assertThat(err(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME, "Aulas Virtuales")).isNull();
        assertThat(err(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME, "a".repeat(80))).isNull();
        assertThat(err(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME, "a".repeat(81))).isNotNull();
        assertThat(err(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME, "con\nsalto")).isNotNull();

        assertThat(err(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_ID, "mi-cliente_01")).isNull();
        assertThat(err(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_ID, "a".repeat(128))).isNull();
        assertThat(err(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_ID, "a".repeat(129))).isNotNull();
        assertThat(err(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_ID, "con espacio")).isNotNull();
        assertThat(err(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_ID, "usuario:clave")).isNotNull();   // the «:» separates user and password in Basic
    }

    @Test
    void settingRegistryRejectsAnEstablishmentNameWithoutLettersOrDigits() {
        // the name reaches the Paybox sanitised (without & = { } < >): one without any letter or digit would leave nothing to show. A blank value
        // is not here: it never reaches the validator, it deletes the setting (PlatformSettingServiceTest#aBlankEstablishmentNameClearsTheSettingInsteadOfBeingValidated)
        for (String name : new String[] {"&&&", "{}", "<>", "&= {}<>", "---", "...", "😀", "\u200b"}) {
            assertThat(err(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME, name)).as("nombre «%s»", name).contains("letra");
        }
        // one letter or digit in any alphabet is enough, even with symbols around it
        for (String name : new String[] {"Academia Ñandú 2", "Aulas Virtuales", "Ríos & Asociados", "&&&A", "2", "Ñ", "{7}", "日本語", "a".repeat(80)}) {
            assertThat(err(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME, name)).as("nombre «%s»", name).isNull();
        }
        // what it already rejected stays the same (the length-cap message and the control-character one)
        assertThat(err(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME, "a".repeat(81))).contains("80");
        assertThat(err(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME, "con\nsalto")).contains("control");
    }

    @Test
    void unknownKeysAreRejected() {
        assertThatThrownBy(() -> SettingRegistry.require("nope.nothing")).isInstanceOf(DomainException.class);
    }
}
