package cloud.aulasvirtuales.lms.billing.internal.web;

import cloud.aulasvirtuales.lms.billing.internal.BillingPlanStore;
import cloud.aulasvirtuales.lms.billing.internal.paypal.BillingProperties;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalClient;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfig;
import cloud.aulasvirtuales.lms.billing.internal.paypal.PayPalConfigProvider;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PayPalTestRequest;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PayPalTestResult;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PayPalUpdate;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.PayPalView;
import cloud.aulasvirtuales.lms.billing.internal.web.BillingDtos.WebhookRegistration;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import jakarta.validation.Valid;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Pantalla «PayPal» del portal: mismo patrón que /settings/mail (secreto en blanco = conservar; test no persiste). */
@RestController
@RequestMapping("/api/platform/settings/paypal")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformPayPalController {

    private final PlatformSettings settings;
    private final PayPalConfigProvider config;
    private final PayPalClient client;
    private final BillingProperties props;
    private final BillingPlanStore plans;

    public PlatformPayPalController(PlatformSettings settings, PayPalConfigProvider config, PayPalClient client, BillingProperties props,
                                    BillingPlanStore plans) {
        this.plans = plans;
        this.settings = settings;
        this.config = config;
        this.client = client;
        this.props = props;
    }

    @GetMapping
    public PayPalView get() {
        PayPalConfig c = config.current();
        return new PayPalView(settings.view(SettingKeys.PAYPAL), c.mode(), c.configured(), c.webhookConfigured(), props.webhookUrl());
    }

    @PutMapping
    public PayPalView update(@Valid @RequestBody PayPalUpdate body) {
        Map<String, String> values = body.toValues();
        values.forEach(settings::validate);
        PayPalConfig before = config.fresh();
        // Sandbox y live (y dos aplicaciones REST) no comparten producto, planes ni webhook: si cambia el modo o el cliente, los ids
        // guardados no valen en el entorno nuevo. Se limpian antes de guardar para que un id explícito del mismo PUT prevalezca.
        boolean environmentChanged = (values.containsKey(SettingKeys.PAYPAL_MODE) && !modeOf(values.get(SettingKeys.PAYPAL_MODE)).equals(modeOf(before.mode())))
                || (values.containsKey(SettingKeys.PAYPAL_CLIENT_ID) && !blankToEmpty(values.get(SettingKeys.PAYPAL_CLIENT_ID)).equals(blankToEmpty(before.clientId())));
        if (environmentChanged && !blankToEmpty(before.clientId()).isEmpty()) resetEnvironment(before);
        settings.update(actor(), values);
        return get();
    }

    private void resetEnvironment(PayPalConfig before) {
        UUID actor = actor();
        if (!blankToEmpty(before.productId()).isEmpty()) settings.clear(actor, SettingKeys.PAYPAL_PRODUCT_ID);
        if (!blankToEmpty(before.webhookId()).isEmpty()) settings.clear(actor, SettingKeys.PAYPAL_WEBHOOK_ID);
        plans.clearAllPayPalIds();
        // solo claves, nunca valores: el detalle no lleva credenciales ni ids
        settings.recordAudit(actor, "paypal.environment.reset", SettingKeys.PAYPAL_MODE,
                "keys=" + SettingKeys.PAYPAL_PRODUCT_ID + "," + SettingKeys.PAYPAL_WEBHOOK_ID + ",billing_plan.paypal_plan_ids");
    }

    private static String modeOf(String mode) { return mode == null || mode.isBlank() ? "sandbox" : mode.trim(); }

    private static String blankToEmpty(String v) { return v == null ? "" : v.trim(); }

    @PostMapping("/test")
    public PayPalTestResult test(@Valid @RequestBody(required = false) PayPalTestRequest body) {
        PayPalConfig c = config.fresh();
        if (body != null && body.settings() != null) {
            Map<String, String> v = body.settings().toValues();
            v.forEach(settings::validate);
            c = new PayPalConfig(v.getOrDefault(SettingKeys.PAYPAL_MODE, c.mode()), v.getOrDefault(SettingKeys.PAYPAL_CLIENT_ID, c.clientId()),
                    v.getOrDefault(SettingKeys.PAYPAL_CLIENT_SECRET, c.clientSecret()), v.getOrDefault(SettingKeys.PAYPAL_WEBHOOK_ID, c.webhookId()),
                    c.productId());
        }
        long t0 = System.nanoTime();
        PayPalTestResult r;
        try {
            client.token(c);
            r = new PayPalTestResult(true, "Credenciales válidas (" + c.mode() + ")", (System.nanoTime() - t0) / 1_000_000);
        } catch (RuntimeException e) {
            // nunca un 500 por una respuesta inesperada de PayPal: «Probar» informa ok=false
            String why = e instanceof DomainException d ? d.code().slug() : "respuesta-inesperada";
            r = new PayPalTestResult(false, "PayPal rechazó las credenciales o no respondió (" + why + ")", (System.nanoTime() - t0) / 1_000_000);
        }
        settings.recordAudit(actor(), "paypal.test", null, "mode=" + c.mode() + " ok=" + r.ok() + " ms=" + r.elapsedMs());
        return r;
    }

    /** Crea el webhook en PayPal con la URL pública de la API (o reutiliza el que ya apunta ahí) y guarda su id. */
    @PostMapping("/webhook")
    public WebhookRegistration registerWebhook() {
        PayPalConfig c = config.fresh();
        String url = props.webhookUrl();
        String existing = client.listWebhooks(c).stream().filter(w -> url.equals(w.url())).map(PayPalClient.Webhook::id).findFirst().orElse(null);
        boolean created = existing == null;
        String id = created ? client.createWebhook(c, url, PayPalClient.WEBHOOK_EVENTS) : existing;
        settings.update(actor(), Map.of(SettingKeys.PAYPAL_WEBHOOK_ID, id));
        settings.recordAudit(actor(), "paypal.webhook.register", SettingKeys.PAYPAL_WEBHOOK_ID, "created=" + created + " url=" + url);
        return new WebhookRegistration(id, url, created);
    }

    private static UUID actor() { return AuthenticatedPrincipal.current().userId(); }
}
