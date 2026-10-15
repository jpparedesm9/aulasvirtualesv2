package cloud.aulasvirtuales.lms.ai.internal.web;

import cloud.aulasvirtuales.lms.ai.AiSlot;
import cloud.aulasvirtuales.lms.ai.internal.capacity.AiLeases;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiCatalog;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiCatalog.Assignment;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiModelSpec;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfig;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfigProvider;
import cloud.aulasvirtuales.lms.ai.internal.resilience.AiCircuitBreaker;
import cloud.aulasvirtuales.lms.ai.internal.usage.AiUsageQueries;
import cloud.aulasvirtuales.lms.ai.internal.web.AiDtos.AssignmentUpdate;
import cloud.aulasvirtuales.lms.ai.internal.web.AiDtos.AssignmentView;
import cloud.aulasvirtuales.lms.ai.internal.web.AiDtos.ModelUsageView;
import cloud.aulasvirtuales.lms.ai.internal.web.AiDtos.ModelView;
import cloud.aulasvirtuales.lms.ai.internal.web.AiDtos.TenantUsageView;
import cloud.aulasvirtuales.lms.ai.internal.web.AiDtos.UsageView;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Secciones Profesores / Estudiantes / Embeddings y uso (spec §8). */
@RestController
@RequestMapping("/api/platform/ai")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformAiAssignmentsController {

    private final AiCatalog catalog;
    private final AiConfigProvider config;
    private final AiUsageQueries usage;
    private final AiLeases leases;
    private final PlatformSettings settings;
    private final AiCircuitBreaker breaker;

    public PlatformAiAssignmentsController(AiCatalog catalog, AiConfigProvider config, AiUsageQueries usage, AiLeases leases, PlatformSettings settings, AiCircuitBreaker breaker) {
        this.breaker = breaker;
        this.catalog = catalog;
        this.config = config;
        this.usage = usage;
        this.leases = leases;
        this.settings = settings;
    }

    @GetMapping("/assignments")
    public List<AssignmentView> assignments() {
        AiConfig cfg = config.current();
        return List.of(AiSlot.TEACHER, AiSlot.STUDENT, AiSlot.EMBEDDING).stream().map(s -> view(s, cfg)).toList();
    }

    @PutMapping("/assignments/{slot}")
    public AssignmentView assign(@PathVariable AiSlot slot, @Valid @RequestBody AssignmentUpdate body) {
        catalog.assign(slot, body.primaryModelId(), body.fallbackModelIds(), body.temperature(), body.maxTokens());
        settings.recordAudit(actor(), "ai.assignment.update", null, "slot=" + slot + " primary=" + body.primaryModelId() + " fallbacks=" + body.fallbackModelIds()
                + " temperature=" + body.temperature() + " maxTokens=" + body.maxTokens());
        return view(slot, config.current());
    }

    @GetMapping("/usage")
    public UsageView usage(@RequestParam(defaultValue = "30") int days) {
        int d = Math.max(1, Math.min(days, 365));
        List<ModelUsageView> models = usage.byModel(d).stream().map(m -> new ModelUsageView(m.provider(), m.modelId(), m.calls(), m.promptTokens(),
                m.completionTokens(), m.cachedTokens(), m.costUsd(), m.fallbackCalls(), m.cacheCalls(), m.errorCalls(), m.p50LatencyMs(), m.p95LatencyMs(),
                m.p95QueueMs(), breaker.isOpen(m.provider() + ":" + m.modelId()))).toList();
        List<TenantUsageView> tenants = usage.topTenants(d, 20).stream().map(t -> new TenantUsageView(t.tenantId(), t.calls(), t.costUsd())).toList();
        return new UsageView(d, models, tenants, leases.liveByModel());
    }

    private AssignmentView view(AiSlot slot, AiConfig cfg) {
        Assignment a = catalog.assignments().get(slot);
        AiModelSpec p = a == null || a.primaryId() == null ? null : catalog.byId(a.primaryId()).orElse(null);
        List<ModelView> fallbacks = a == null ? List.of() : a.fallbackIds().stream().map(id -> catalog.byId(id).map(m -> ModelView.of(m, true))).flatMap(java.util.Optional::stream).toList();
        boolean ready = p != null && p.active() && cfg.isConfigured(p.provider());
        return new AssignmentView(slot, p == null ? null : ModelView.of(p, true), fallbacks,
                a == null ? 0.3 : a.temperature(), a == null ? null : a.maxTokens(), ready);
    }

    private static UUID actor() { return AuthenticatedPrincipal.current().userId(); }
}
