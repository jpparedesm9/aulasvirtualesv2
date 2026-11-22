package cloud.aulasvirtuales.lms.pagoplux.internal.web;

import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxConfig;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxConfigProvider;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxProperties;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxDtos.PagoPluxTestResult;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxDtos.PagoPluxUpdate;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxDtos.PagoPluxView;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import jakarta.validation.Valid;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Class: PlatformPagoPluxController
 *
 * Pantalla «PagoPlux» del portal (spec 2026-11-18 §6): mismo patrón que /settings/paypal (secreto en blanco = conservar; el secreto nunca
 * se devuelve), pero sin llamadas a PagoPlux: «probar» solo revisa que la configuración guardada esté completa. Activar PagoPlux exige
 * esa configuración completa y la pimienta del hash de la aplicación.
 */
@RestController
@RequestMapping("/api/platform/settings/pagoplux")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformPagoPluxController {

    /** Cómo se nombra la pimienta en {@code missing}: no es un ajuste del portal sino una propiedad (variable de entorno) de la aplicación. */
    static final String PEPPER_PROPERTY = "app.pagoplux.hash-pepper";

    private final PlatformSettings settings;
    private final PagoPluxConfigProvider config;
    private final PagoPluxProperties props;
    private final String webhookUrl;

    /** {@code publicApiBaseUrl} es la misma base pública de la API que usa PayPal ({@code app.billing.public-api-base-url}). */
    public PlatformPagoPluxController(PlatformSettings settings, PagoPluxConfigProvider config, PagoPluxProperties props,
                                      @Value("${app.billing.public-api-base-url:}") String publicApiBaseUrl) {
        this.settings = settings;
        this.config = config;
        this.props = props;
        this.webhookUrl = publicApiBaseUrl.replaceAll("/+$", "") + "/api/webhooks/pagoplux";
    }

    @GetMapping
    public PagoPluxView get() {
        PagoPluxConfig c = config.fresh();
        List<String> missing = missing(c);
        return new PagoPluxView(settings.view(fields()), missing.isEmpty(), c.enabled(), missing, webhookUrl);
    }

    @PutMapping
    public PagoPluxView update(@Valid @RequestBody PagoPluxUpdate body) {
        // quien no es una persona de la plataforma recibe 403 antes de validar nada
        UUID actor = actor();
        Map<String, String> values = body.toValues();
        values.forEach(settings::validate);
        // se decide con lo que quedaría guardado tras este PUT (no solo con lo ya guardado); si se rechaza, no se escribe nada
        if ("true".equals(values.get(SettingKeys.PAGOPLUX_ENABLED))) {
            List<String> missing = missing(config.afterApplying(values));
            if (!missing.isEmpty()) throw new DomainException(ErrorCode.PAGOPLUX_INCOMPLETE).withProperty("missing", missing);
        }
        settings.update(actor, values);
        // solo claves, nunca valores: el detalle no lleva credenciales
        if (!values.isEmpty()) settings.recordAudit(actor, "pagoplux.update", null, "keys=" + String.join(",", new TreeSet<>(values.keySet())));
        return get();
    }

    /** Revisa la configuración guardada; no llama a PagoPlux ni guarda nada. */
    @PostMapping("/test")
    public PagoPluxTestResult test() {
        UUID actor = actor();
        PagoPluxConfig c = config.fresh();
        List<String> missing = missing(c);
        PagoPluxTestResult r = new PagoPluxTestResult(missing.isEmpty(), missing);
        settings.recordAudit(actor, "pagoplux.test", null, "mode=" + c.mode() + " ok=" + r.ok() + " missing=" + missing.size());
        return r;
    }

    /** Lo que falta para cobrar: los ajustes del portal (según {@link PagoPluxConfig#missing()}) y la pimienta del hash de la aplicación. */
    private List<String> missing(PagoPluxConfig c) {
        List<String> m = new ArrayList<>(c.missing());
        if (!props.hasPepper()) m.add(PEPPER_PROPERTY);
        return List.copyOf(m);
    }

    private static List<String> fields() {
        List<String> keys = new ArrayList<>(SettingKeys.PAGOPLUX);
        keys.add(SettingKeys.BILLING_PAGOPLUX_FEE_BP);
        keys.add(SettingKeys.BILLING_PAGOPLUX_FEE_FIXED_CENTS);
        keys.add(SettingKeys.BILLING_PAGOPLUX_TAX_MODE);
        return keys;
    }

    /** Defensa en profundidad (como la bandeja): además de PLATFORM_ADMIN, el principal tiene que ser una persona de la plataforma. */
    private static UUID actor() {
        AuthenticatedPrincipal p = AuthenticatedPrincipal.current();
        if (p.kind() != AuthenticatedPrincipal.Kind.PLATFORM || p.userId() == null) throw new DomainException(ErrorCode.FORBIDDEN);
        return p.userId();
    }
}
