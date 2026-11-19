package cloud.aulasvirtuales.lms.pagoplux.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxConfigProvider;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxProperties;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxDtos.PagoPluxUpdate;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxDtos.PagoPluxView;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.support.PagoPluxTestSettings;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Ajustes de PagoPlux del portal (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §5 y §6): mismo patrón que PayPal. */
class PlatformPagoPluxControllerTest extends BillingTestSupport {

    private static final String URI = "/api/platform/settings/pagoplux";

    /** Todo lo necesario para cobrar, sin el interruptor: el cuerpo completo de un PUT que aún no activa PagoPlux. */
    private static final String FULL_BODY_WITHOUT_ENABLED = "\"mode\":\"sandbox\",\"establishmentEmail\":\"" + PagoPluxTestSettings.ESTABLISHMENT_EMAIL
            + "\",\"establishmentName\":\"" + PagoPluxTestSettings.ESTABLISHMENT_NAME + "\",\"webhookClientId\":\"" + PagoPluxTestSettings.WEBHOOK_CLIENT_ID
            + "\",\"webhookClientSecret\":\"" + PagoPluxTestSettings.WEBHOOK_CLIENT_SECRET + "\",\"feeBp\":" + PagoPluxTestSettings.FEE_BP
            + ",\"feeFixedCents\":" + PagoPluxTestSettings.FEE_FIXED_CENTS + ",\"taxMode\":\"" + PagoPluxTestSettings.TAX_MODE + "\"";

    @Autowired PagoPluxConfigProvider provider;
    @Autowired PlatformPagoPluxController controller;

    @AfterEach
    void clearPagoPlux() {
        SecurityContextHolder.clearContext();
        PagoPluxTestSettings.clear(settings, rootId);
    }

    /** Llamar al controlador sin HTTP exige poner el principal a mano: con la autoridad de administrador de la plataforma y el tipo que se indique. */
    private static void authenticateAs(AuthenticatedPrincipal principal) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of(new SimpleGrantedAuthority("PLATFORM_ADMIN"))));
    }

    @Test
    void viewMasksSecret() {
        PagoPluxTestSettings.configure(settings, rootId);
        MvcTestResult r = platformGet(URI);
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        String body = TenantApi.body(r);
        assertThat(body).doesNotContain(PagoPluxTestSettings.WEBHOOK_CLIENT_SECRET).contains("\"last4\":\"6789\"")
                .contains("\"ready\":true").contains("\"enabled\":true").contains("\"missing\":[]")
                .contains("\"webhookUrl\":\"https://api.aulasvirtuales.cloud/api/webhooks/pagoplux\"")
                .contains(PagoPluxTestSettings.ESTABLISHMENT_EMAIL);
    }

    @Test
    void viewOfAnEmptyConfigurationListsWhatIsMissing() {
        MvcTestResult r = platformGet(URI);
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        String body = TenantApi.body(r);
        assertThat(body).contains("\"ready\":false").contains("\"enabled\":false");
        assertThat(missing(body)).contains(SettingKeys.PAGOPLUX_ESTABLISHMENT_EMAIL, SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME,
                SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_ID, SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET, SettingKeys.BILLING_PAGOPLUX_FEE_BP,
                SettingKeys.BILLING_PAGOPLUX_FEE_FIXED_CENTS);
    }

    @Test
    void blankSecretIsKept() {
        PagoPluxTestSettings.configure(settings, rootId);
        // secreto en blanco (y otro campo cambiado): se conserva el secreto y se guarda lo demás
        assertThat(platformPut(URI, "{\"webhookClientSecret\":\"\",\"establishmentName\":\"Otro nombre\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(settings.fresh().values()).containsEntry(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET, PagoPluxTestSettings.WEBHOOK_CLIENT_SECRET)
                .containsEntry(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME, "Otro nombre");
        // secreto omitido: igual
        assertThat(platformPut(URI, "{\"establishmentName\":\"Nombre final\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(settings.fresh().values()).containsEntry(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET, PagoPluxTestSettings.WEBHOOK_CLIENT_SECRET);
        // con una clave nueva se reemplaza, y la respuesta no la devuelve
        MvcTestResult r = platformPut(URI, "{\"webhookClientSecret\":\"otra-clave-abcdefghij\"}");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.body(r)).doesNotContain("otra-clave-abcdefghij").doesNotContain(PagoPluxTestSettings.WEBHOOK_CLIENT_SECRET)
                .contains("\"last4\":\"ghij\"");
        assertThat(settings.fresh().values()).containsEntry(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET, "otra-clave-abcdefghij");
    }

    @Test
    void enablingWithoutRequiredFieldsIs422() {
        MvcTestResult r = platformPut(URI, "{\"enabled\":\"true\",\"mode\":\"sandbox\",\"establishmentEmail\":\"" + PagoPluxTestSettings.ESTABLISHMENT_EMAIL + "\"}");
        assertThat(r.getResponse().getStatus()).isEqualTo(422);
        String body = TenantApi.body(r);
        assertThat(body).contains("\"code\":\"PAGOPLUX_INCOMPLETE\"");
        assertThat(missing(body)).contains(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME, SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_ID,
                SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET, SettingKeys.BILLING_PAGOPLUX_FEE_BP, SettingKeys.BILLING_PAGOPLUX_FEE_FIXED_CENTS)
                .doesNotContain(SettingKeys.PAGOPLUX_ESTABLISHMENT_EMAIL);
        // el PUT se rechaza entero: ni el interruptor ni el correo llegan a guardarse
        assertThat(settings.fresh().values()).doesNotContainKeys(SettingKeys.PAGOPLUX_ENABLED, SettingKeys.PAGOPLUX_ESTABLISHMENT_EMAIL);
    }

    @Test
    void enablingWithEverythingSucceedsAndIsAudited() {
        MvcTestResult r = platformPut(URI, "{\"enabled\":\"true\"," + FULL_BODY_WITHOUT_ENABLED + "}");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.body(r)).contains("\"enabled\":true").contains("\"ready\":true").doesNotContain(PagoPluxTestSettings.WEBHOOK_CLIENT_SECRET);
        assertThat(settings.fresh().values()).containsEntry(SettingKeys.PAGOPLUX_ENABLED, "true")
                .containsEntry(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET, PagoPluxTestSettings.WEBHOOK_CLIENT_SECRET)
                .containsEntry(SettingKeys.BILLING_PAGOPLUX_FEE_BP, String.valueOf(PagoPluxTestSettings.FEE_BP))
                .containsEntry(SettingKeys.BILLING_PAGOPLUX_TAX_MODE, PagoPluxTestSettings.TAX_MODE);
        // la auditoría lleva solo las claves, nunca valores
        String audit = TenantApi.body(platformGet("/api/platform/audit?limit=10"));
        assertThat(audit).contains("pagoplux.update").contains("keys=")
                .contains(SettingKeys.PAGOPLUX_ENABLED).contains(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET).contains(SettingKeys.BILLING_PAGOPLUX_FEE_BP)
                .doesNotContain(PagoPluxTestSettings.WEBHOOK_CLIENT_SECRET).doesNotContain(PagoPluxTestSettings.ESTABLISHMENT_EMAIL)
                .doesNotContain(PagoPluxTestSettings.WEBHOOK_CLIENT_ID);
    }

    @Test
    void enablingUsesWhatWasAlreadyStoredAndWhatThePutChanges() {
        // primero todo menos el interruptor: guardar no activa nada
        assertThat(platformPut(URI, "{" + FULL_BODY_WITHOUT_ENABLED + "}").getResponse().getStatus()).isEqualTo(200);
        assertThat(settings.fresh().values()).doesNotContainKey(SettingKeys.PAGOPLUX_ENABLED);
        // un PUT que vacía un campo requerido y activa a la vez se rechaza (cuenta lo que quedaría, no solo lo guardado)
        MvcTestResult bad = platformPut(URI, "{\"enabled\":\"true\",\"establishmentEmail\":\"\"}");
        assertThat(bad.getResponse().getStatus()).isEqualTo(422);
        assertThat(missing(TenantApi.body(bad))).containsExactly(SettingKeys.PAGOPLUX_ESTABLISHMENT_EMAIL);
        assertThat(settings.fresh().values()).containsEntry(SettingKeys.PAGOPLUX_ESTABLISHMENT_EMAIL, PagoPluxTestSettings.ESTABLISHMENT_EMAIL)
                .doesNotContainKey(SettingKeys.PAGOPLUX_ENABLED);
        // lo guardado basta: activar con el secreto en blanco (se conserva) funciona
        MvcTestResult ok = platformPut(URI, "{\"enabled\":\"true\",\"webhookClientSecret\":\"\"}");
        assertThat(ok.getResponse().getStatus()).isEqualTo(200);
        assertThat(settings.fresh().values()).containsEntry(SettingKeys.PAGOPLUX_ENABLED, "true");
        // apagar nunca exige nada
        assertThat(platformPut(URI, "{\"enabled\":\"false\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(settings.fresh().values()).containsEntry(SettingKeys.PAGOPLUX_ENABLED, "false");
    }

    @Test
    void enablingWithoutThePepperIs422EvenWithTheWholeConfiguration() {
        // la pimienta es una propiedad de la aplicación (en las pruebas vale «test-pepper»): se prueba con un controlador de otra aplicación sin ella
        PagoPluxTestSettings.configure(settings, rootId);
        // se llama al controlador sin HTTP: el actor (una persona de la plataforma) se comprueba antes que nada
        authenticateAs(new AuthenticatedPrincipal(rootId, null, AuthenticatedPrincipal.Kind.PLATFORM, "es"));
        for (String pepper : new String[] {"", "   "}) {
            PlatformPagoPluxController withoutPepper = new PlatformPagoPluxController(settings, provider,
                    new PagoPluxProperties(pepper, true, Duration.ofHours(2), Duration.ofMinutes(2), 10, 200, 5, Duration.ofMinutes(15), Duration.ofMinutes(30)), "https://api.aulasvirtuales.cloud/");
            assertThatThrownBy(() -> withoutPepper.update(new PagoPluxUpdate("true", null, null, null, null, null, null, null, null)))
                    .isInstanceOfSatisfying(DomainException.class, e -> {
                        assertThat(e.code()).isEqualTo(ErrorCode.PAGOPLUX_INCOMPLETE);
                        assertThat(e.properties()).containsEntry("missing", List.of("app.pagoplux.hash-pepper"));
                    });
            // la vista también lo cuenta: con los ajustes completos pero sin pimienta no está listo
            PagoPluxView view = withoutPepper.get();
            assertThat(view.ready()).isFalse();
            assertThat(view.missing()).containsExactly("app.pagoplux.hash-pepper");
            assertThat(view.webhookUrl()).isEqualTo("https://api.aulasvirtuales.cloud/api/webhooks/pagoplux");   // sin barra doble
        }
        // con la pimienta del contexto sí está listo
        assertThat(TenantApi.body(platformGet(URI))).contains("\"ready\":true");
    }

    @Test
    void disablingOnAnEmptyConfigurationIsAllowed() {
        assertThat(platformPut(URI, "{\"enabled\":\"false\"}").getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void testReportsMissing() {
        MvcTestResult r = platformPost(URI + "/test", "{}");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        String body = TenantApi.body(r);
        assertThat(body).contains("\"ok\":false");
        assertThat(missing(body)).contains(SettingKeys.PAGOPLUX_ESTABLISHMENT_EMAIL, SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET, SettingKeys.BILLING_PAGOPLUX_FEE_BP);

        PagoPluxTestSettings.configure(settings, rootId);
        MvcTestResult ok = platformPost(URI + "/test", "{}");
        assertThat(ok.getResponse().getStatus()).isEqualTo(200);
        assertThat(TenantApi.body(ok)).contains("\"ok\":true").contains("\"missing\":[]");
        assertThat(TenantApi.body(platformGet("/api/platform/audit?limit=5"))).contains("pagoplux.test");
    }

    @Test
    void testWorksWithoutABody() {
        PagoPluxTestSettings.configure(settings, rootId);
        assertThat(TenantApi.body(platform.post(root, URI + "/test", ""))).contains("\"ok\":true");
    }

    @Test
    void tenantTokenIsRejected() {
        assertThat(api.get(admin, URI).getResponse().getStatus()).isIn(401, 403);
        assertThat(api.put(admin, URI, "{\"mode\":\"prod\"}").getResponse().getStatus()).isIn(401, 403);
        assertThat(api.post(admin, URI + "/test", "{}").getResponse().getStatus()).isIn(401, 403);
        assertThat(settings.fresh().values()).doesNotContainKey(SettingKeys.PAGOPLUX_MODE);
    }

    @Test
    void actorMustBeAPlatformPrincipal() {
        // defensa en profundidad, igual que la bandeja: aun con la autoridad PLATFORM_ADMIN, un principal que no es de la plataforma recibe 403
        // antes de validar nada y sin dejar rastro (ni ajuste ni auditoría)
        long auditBefore = superuserCount("SELECT count(*) FROM platform_audit WHERE action LIKE 'pagoplux.%'");
        PagoPluxUpdate rename = new PagoPluxUpdate(null, null, null, "Intruso", null, null, null, null, null);
        PagoPluxUpdate invalidMode = new PagoPluxUpdate(null, "live", null, null, null, null, null, null, null);
        for (AuthenticatedPrincipal outsider : List.of(
                new AuthenticatedPrincipal(UUID.randomUUID(), t.tenantId(), AuthenticatedPrincipal.Kind.USER, "es"),
                new AuthenticatedPrincipal(null, null, AuthenticatedPrincipal.Kind.PLATFORM, "es"))) {
            authenticateAs(outsider);
            assertThatThrownBy(() -> controller.update(rename)).isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.FORBIDDEN));
            assertThatThrownBy(() -> controller.update(invalidMode)).isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.FORBIDDEN));
            assertThatThrownBy(controller::test).isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.FORBIDDEN));
        }
        assertThat(settings.fresh().values()).doesNotContainKeys(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME, SettingKeys.PAGOPLUX_MODE);
        assertThat(superuserCount("SELECT count(*) FROM platform_audit WHERE action LIKE 'pagoplux.%'")).isEqualTo(auditBefore);

        // control: con un principal de plataforma con persona el mismo controlador funciona
        authenticateAs(new AuthenticatedPrincipal(rootId, null, AuthenticatedPrincipal.Kind.PLATFORM, "es"));
        assertThat(controller.update(rename)).isNotNull();
        assertThat(controller.test().ok()).isFalse();
        assertThat(settings.fresh().values()).containsEntry(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME, "Intruso");
    }

    @Test
    void invalidModeIs422() {
        assertThat(platformPut(URI, "{\"mode\":\"live\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(platformPut(URI, "{\"taxMode\":\"BASE15\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(platformPut(URI, "{\"feeBp\":5000}").getResponse().getStatus()).isEqualTo(422);
        assertThat(platformPut(URI, "{\"enabled\":\"yes\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(settings.fresh().values()).doesNotContainKeys(SettingKeys.PAGOPLUX_MODE, SettingKeys.BILLING_PAGOPLUX_TAX_MODE,
                SettingKeys.BILLING_PAGOPLUX_FEE_BP, SettingKeys.PAGOPLUX_ENABLED);
    }

    @Test
    void anEstablishmentNameWithoutLettersOrDigitsIs422AndAValidOneIsStored() {
        // 422 como el resto de validadores (la excepción de dominio lleva la clave del ajuste en sus args y esos args no repiten el valor, que es
        // lo único que se afirma sobre el texto del error); no se guarda nada
        for (String name : new String[] {"&&&", "{}", "---"}) {
            MvcTestResult r = platformPut(URI, "{\"establishmentName\":\"" + name + "\"}");
            assertThat(r.getResponse().getStatus()).as("nombre «%s»", name).isEqualTo(422);
            assertThat(TenantApi.body(r)).contains("\"code\":\"VALIDATION\"");
            assertThatThrownBy(() -> settings.validate(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME, name)).isInstanceOfSatisfying(DomainException.class, e -> {
                assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION);
                assertThat((String) e.args()[0]).startsWith(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME + ": ").doesNotContain(name);
            });
        }
        assertThat(settings.fresh().values()).doesNotContainKey(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME);

        assertThat(platformPut(URI, "{\"establishmentName\":\"Academia Ñandú 2\"}").getResponse().getStatus()).isEqualTo(200);
        assertThat(settings.fresh().values()).containsEntry(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME, "Academia Ñandú 2");
    }

    @Test
    void anInvalidValueStoresNothingFromTheSamePut() {
        assertThat(platformPut(URI, "{\"establishmentName\":\"Aulas\",\"mode\":\"live\"}").getResponse().getStatus()).isEqualTo(422);
        assertThat(settings.fresh().values()).doesNotContainKeys(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME, SettingKeys.PAGOPLUX_MODE);
    }

    @Test
    void settingsReadBackThroughTheViewAfterAPut() {
        MvcTestResult r = platformPut(URI, "{\"mode\":\"prod\",\"feeBp\":350,\"feeFixedCents\":25,\"taxMode\":\"BASE12\"}");
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        assertThat(settings.fresh().values()).contains(Map.entry(SettingKeys.PAGOPLUX_MODE, "prod"), Map.entry(SettingKeys.BILLING_PAGOPLUX_FEE_BP, "350"),
                Map.entry(SettingKeys.BILLING_PAGOPLUX_FEE_FIXED_CENTS, "25"), Map.entry(SettingKeys.BILLING_PAGOPLUX_TAX_MODE, "BASE12"));
        assertThat(TenantApi.body(r)).contains("\"ready\":false");
    }

    /** El contenido de la lista {@code missing} del cuerpo JSON como lista de claves. */
    private static List<String> missing(String body) {
        int at = body.indexOf("\"missing\":[");
        assertThat(at).as("missing en " + body).isGreaterThanOrEqualTo(0);
        String list = body.substring(at + "\"missing\":[".length(), body.indexOf(']', at));
        if (list.isBlank()) return List.of();
        return Arrays.stream(list.split(",")).map(s -> s.trim().replace("\"", "")).toList();
    }
}
