package cloud.aulasvirtuales.lms.withdrawal.internal.web;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import cloud.aulasvirtuales.lms.withdrawal.internal.PlatformPaymentsQueries;
import cloud.aulasvirtuales.lms.withdrawal.internal.TenantBalance;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalService;
import cloud.aulasvirtuales.lms.withdrawal.internal.web.WithdrawalDtos.PaymentsPage;
import cloud.aulasvirtuales.lms.withdrawal.internal.web.WithdrawalDtos.TenantLedgerView;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Portal: historial unificado con totales y libro mayor de una institución (spec C §5). Solo lectura, solo PLATFORM_ADMIN y con el mismo
 * cableado condicional que {@link PlatformWithdrawalController}. No expone datos de destino, ni cifrados ni en claro.
 */
@RestController
@RequestMapping("/api/platform")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformPaymentsController {

    private static final Set<String> TYPES = Set.of("PLATFORM_PLAN", "ADDON_PACK", "MEMBERSHIP", "REFUND", "WITHDRAWAL");
    /** Valores de {@code billing_payment.provider} (spec 2026-11-18 §4.8). */
    private static final Set<String> PROVIDERS = Set.of("PAYPAL", "PAGOPLUX");

    private final PlatformPaymentsQueries queries;
    private final WithdrawalService service;
    private final TenantLookup tenants;

    public PlatformPaymentsController(PlatformPaymentsQueries queries, WithdrawalService service, TenantLookup tenants) {
        this.queries = queries;
        this.service = service;
        this.tenants = tenants;
    }

    @GetMapping("/payments")
    public PaymentsPage payments(@RequestParam(required = false) String type, @RequestParam(required = false) UUID tenantId,
                                 @RequestParam(required = false) Instant from, @RequestParam(required = false) Instant to,
                                 @RequestParam(required = false) String provider,
                                 @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        String kind = type == null || type.isBlank() ? null : type.trim();
        if (kind != null && !TYPES.contains(kind)) throw new DomainException(ErrorCode.VALIDATION).withProperty("field", "type");
        String by = provider == null || provider.isBlank() ? null : provider.trim();
        if (by != null && !PROVIDERS.contains(by)) throw new DomainException(ErrorCode.VALIDATION).withProperty("field", "provider");
        return new PaymentsPage(queries.page(kind, tenantId, from, to, by, boundedPage(page), boundedSize(size)),
                queries.totals(kind, tenantId, from, to, by));
    }

    /** Cola de trabajo: bajas pedidas que PayPal aún no confirmó y cobros tardíos sin reembolsar, la más antigua primero. */
    @GetMapping("/billing/pending-cancellations")
    public List<PlatformPaymentsQueries.PendingCancellation> pendingCancellations() { return queries.pendingCancellations(); }

    @GetMapping("/ledger/{tenantId}")
    public TenantLedgerView ledger(@PathVariable UUID tenantId, @RequestParam(defaultValue = "0") int page,
                                   @RequestParam(defaultValue = "100") int size) {
        TenantInfo info = tenants.byId(tenantId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        TenantBalance.Snapshot b = service.balanceOf(tenantId);
        return new TenantLedgerView(tenantId, info.slug(), info.name(), b.availableCents(), b.pendingCents(),
                queries.ledger(tenantId, boundedPage(page), boundedSize(size)));
    }

    private static int boundedPage(int page) { return Math.min(Math.max(0, page), 1_000_000); }

    private static int boundedSize(int size) { return Math.min(Math.max(1, size), 100); }
}
