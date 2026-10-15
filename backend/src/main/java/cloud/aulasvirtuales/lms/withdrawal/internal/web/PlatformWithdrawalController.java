package cloud.aulasvirtuales.lms.withdrawal.internal.web;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import cloud.aulasvirtuales.lms.withdrawal.internal.TenantBalance;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalService;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStatus;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import cloud.aulasvirtuales.lms.withdrawal.internal.web.WithdrawalDtos.PaidRequest;
import cloud.aulasvirtuales.lms.withdrawal.internal.web.WithdrawalDtos.PlatformWithdrawalDetail;
import cloud.aulasvirtuales.lms.withdrawal.internal.web.WithdrawalDtos.PlatformWithdrawalRow;
import cloud.aulasvirtuales.lms.withdrawal.internal.web.WithdrawalDtos.RejectRequest;
import cloud.aulasvirtuales.lms.withdrawal.internal.web.WithdrawalDtos.WithdrawalCounts;
import jakarta.validation.Valid;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Portal: cola de retiros, detalle con los datos para pagar y acciones (spec C §5). Solo PLATFORM_ADMIN, que solo lleva un token de
 * plataforma emitido para el host de la plataforma (PrincipalJwtConverter); las transiciones del servicio reciben solo un id y no tienen
 * otra ruta. El actor es siempre la persona autenticada, nunca el cuerpo. Cada lectura en claro del destino queda en
 * {@code platform_audit} y en {@code withdrawal_event} (DESTINATION_READ) y responde {@code no-store}; cada transición que cambia algo
 * queda en {@code platform_audit}. La auditoría nunca lleva el destino.
 */
@RestController
@RequestMapping("/api/platform/withdrawals")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformWithdrawalController {

    static final int REASON_MAX = 500;
    static final int REFERENCE_MAX = 120;

    private final WithdrawalService service;
    private final WithdrawalStore store;
    private final TenantLookup tenants;
    private final PlatformSettings platformSettings;

    public PlatformWithdrawalController(WithdrawalService service, WithdrawalStore store, TenantLookup tenants, PlatformSettings platformSettings) {
        this.service = service;
        this.store = store;
        this.tenants = tenants;
        this.platformSettings = platformSettings;
    }

    @GetMapping
    public List<PlatformWithdrawalRow> list(@RequestParam(required = false) String status, @RequestParam(required = false) UUID tenantId,
                                            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        List<Withdrawal> ws = store.page(parseStatus(status), tenantId, Math.min(Math.max(0, page), 1_000_000), Math.min(Math.max(1, size), 100));
        Map<UUID, Optional<TenantInfo>> infos = new HashMap<>();
        Map<UUID, Long> available = new HashMap<>();   // un saldo por institución distinta, no por fila
        return ws.stream().map(w -> WithdrawalDtos.row(w, infos.computeIfAbsent(w.tenantId(), tenants::byId).orElse(null),
                available.computeIfAbsent(w.tenantId(), id -> service.balanceOf(id).availableCents()))).toList();
    }

    @GetMapping("/counts")
    public WithdrawalCounts counts() {
        WithdrawalStore.Counts c = store.counts();
        return new WithdrawalCounts(c.requested(), c.approved());
    }

    /**
     * Descifra el destino: la lectura se registra antes de responder y la respuesta no se guarda en ninguna caché. Si el destino no se
     * puede descifrar responde igual la fila y el historial, con {@code destination: null} y el motivo, para poder rechazar (F1).
     */
    @GetMapping("/{id}")
    public ResponseEntity<PlatformWithdrawalDetail> detail(@PathVariable UUID id) {
        UUID actor = actor();
        Withdrawal w = store.byId(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        WithdrawalService.DestinationRead read = service.readDestination(id, actor);
        TenantBalance.Snapshot b = service.balanceOf(w.tenantId());
        PlatformWithdrawalDetail body = new PlatformWithdrawalDetail(WithdrawalDtos.row(w, tenants.byId(w.tenantId()).orElse(null), b.availableCents()),
                read.destination(), read.readable(), read.issue() == null ? null : read.issue().name(), b.pendingCents(),
                store.events(id).stream().map(WithdrawalDtos::event).toList());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    @PostMapping("/{id}/approve")
    public PlatformWithdrawalRow approve(@PathVariable UUID id) {
        UUID actor = actor();
        WithdrawalService.Result r = service.approve(id, actor);
        if (r.changed()) audit(actor, "withdrawal.approve", r.withdrawal(), "");
        return row(r.withdrawal());
    }

    @PostMapping("/{id}/reject")
    public PlatformWithdrawalRow reject(@PathVariable UUID id, @Valid @RequestBody RejectRequest body) {
        UUID actor = actor();
        String reason = clean(body.reason(), "reason", REASON_MAX);
        WithdrawalService.Result r = service.reject(id, actor, reason);
        if (r.changed()) audit(actor, "withdrawal.reject", r.withdrawal(), "");
        return row(r.withdrawal());
    }

    @PostMapping("/{id}/paid")
    public PlatformWithdrawalRow paid(@PathVariable UUID id, @Valid @RequestBody PaidRequest body) {
        UUID actor = actor();
        String reference = clean(body.reference(), "reference", REFERENCE_MAX);
        WithdrawalService.Result r = service.markPaid(id, actor, reference);
        if (r.changed()) audit(actor, "withdrawal.paid", r.withdrawal(), " reference=" + r.withdrawal().paidReference());
        return row(r.withdrawal());
    }

    private void audit(UUID actor, String action, Withdrawal w, String extra) {
        platformSettings.recordAudit(actor, action, null, "withdrawal=" + w.id() + " tenant=" + w.tenantId() + " grossCents=" + w.grossCents() + extra);
    }

    private PlatformWithdrawalRow row(Withdrawal w) {
        return WithdrawalDtos.row(w, tenants.byId(w.tenantId()).orElse(null), service.balanceOf(w.tenantId()).availableCents());
    }

    private static WithdrawalStatus parseStatus(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return WithdrawalStatus.valueOf(s.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new DomainException(ErrorCode.VALIDATION).withProperty("field", "status");
        }
    }

    /**
     * Motivo y referencia se muestran a la institución, van en correos y en la auditoría (Q7): recortados, con longitud acotada y sin
     * caracteres de control, saltos de línea (también U+2028/U+2029) ni controles bidireccionales que puedan falsear el texto mostrado.
     */
    static String clean(String value, String field, int max) {
        String v = value == null ? "" : value.strip();
        if (v.isEmpty() || v.length() > max) throw invalid(field);
        for (int i = 0; i < v.length(); ) {
            int cp = v.codePointAt(i);
            int type = Character.getType(cp);
            if (type == Character.CONTROL || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR
                    || (cp >= 0x202A && cp <= 0x202E) || (cp >= 0x2066 && cp <= 0x2069)) {
                throw invalid(field);
            }
            i += Character.charCount(cp);
        }
        return v;
    }

    private static DomainException invalid(String field) { return new DomainException(ErrorCode.VALIDATION).withProperty("field", field); }

    /** Defensa en profundidad: además de PLATFORM_ADMIN, el principal tiene que ser una persona de la plataforma. */
    private static UUID actor() {
        AuthenticatedPrincipal p = AuthenticatedPrincipal.current();
        if (p.kind() != AuthenticatedPrincipal.Kind.PLATFORM || p.userId() == null) throw new DomainException(ErrorCode.FORBIDDEN);
        return p.userId();
    }
}
