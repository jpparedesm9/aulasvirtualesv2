package cloud.aulasvirtuales.lms.pagoplux.internal.web;

import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService;
import cloud.aulasvirtuales.lms.pagoplux.internal.IntentService.IntentCreated;
import cloud.aulasvirtuales.lms.pagoplux.internal.SettlementService;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxDtos.ClaimBody;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxDtos.IntentBody;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxDtos.IntentStatusView;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Class: PublicIntentController
 *
 * Pedido de pago sin sesión (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.4 y §5), resuelto por el host de la institución
 * (nunca por el cuerpo). Crear solo vale para {@code MEMBERSHIP} (el alta pública): el pedido no lleva usuario y es el consumidor de la
 * membresía quien exige que la suscripción sea una {@code PENDING} reciente de esta institución. Consultar el estado y reclamar la transacción usan el id aleatorio
 * del pedido y solo dentro de su institución. El tope por IP y minuto de la creación está en {@code RateLimitFilter}; el permiso de
 * {@code /api/public/**} lo da {@code SecurityConfig}, igual que el de la membresía pública.
 */
@RestController
@RequestMapping("/api/public/pagoplux")
public class PublicIntentController {

    private final IntentService intents;
    private final SettlementService settlement;

    public PublicIntentController(IntentService intents, SettlementService settlement) {
        this.intents = intents;
        this.settlement = settlement;
    }

    @PostMapping("/intents")
    public IntentCreated create(@Valid @RequestBody IntentBody body) {
        UUID tenantId = tenant();
        if (!"MEMBERSHIP".equals(body.purpose())) throw new DomainException(ErrorCode.FORBIDDEN);
        return intents.create(body.toCommand(tenantId, null));
    }

    @GetMapping("/intents/{id}")
    public IntentStatusView status(@PathVariable UUID id) { return IntentStatusView.of(intents.status(tenant(), id)); }

    /**
     * Reclamo del navegador tras pagar (spec §4.4, paso 4): ruta exacta, sin variable, para el tope por IP de {@code RateLimitFilter}. 422
     * con un cuerpo inválido, 404 si el pedido no es de la institución del host, 409 si la transacción es de otro pedido. Responde el estado
     * público del pedido (sin la nota interna).
     */
    @PostMapping("/claim")
    public IntentStatusView claim(@Valid @RequestBody ClaimBody body) {
        return IntentStatusView.of(settlement.claim(tenant(), body.intentId(), body.transactionId()));
    }

    /** En un host de plataforma no hay institución: 404, como la membresía pública. */
    private static UUID tenant() {
        if (TenantContext.isPlatform()) throw new DomainException(ErrorCode.NOT_FOUND);
        return TenantContext.require();
    }
}
