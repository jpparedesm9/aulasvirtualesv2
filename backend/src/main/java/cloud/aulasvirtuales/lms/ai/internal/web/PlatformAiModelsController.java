package cloud.aulasvirtuales.lms.ai.internal.web;

import cloud.aulasvirtuales.lms.ai.internal.capacity.AiCapacity;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiCatalog;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiCatalog.ModelInput;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiModelSpec;
import cloud.aulasvirtuales.lms.ai.internal.resilience.AiCircuitBreaker;
import cloud.aulasvirtuales.lms.ai.internal.web.AiDtos.ModelTestResult;
import cloud.aulasvirtuales.lms.ai.internal.web.AiDtos.ModelUpsert;
import cloud.aulasvirtuales.lms.ai.internal.web.AiDtos.ModelView;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Catálogo de modelos del portal (spec §8). */
@RestController
@RequestMapping("/api/platform/ai/models")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformAiModelsController {

    private static final int MAX_EXTRA_PARAMS = 20;

    private final AiCatalog catalog;
    private final AiModelProbe probe;
    private final AiCapacity capacity;
    private final AiCircuitBreaker breaker;
    private final PlatformSettings settings;

    public PlatformAiModelsController(AiCatalog catalog, AiModelProbe probe, AiCapacity capacity, AiCircuitBreaker breaker, PlatformSettings settings) {
        this.catalog = catalog;
        this.probe = probe;
        this.capacity = capacity;
        this.breaker = breaker;
        this.settings = settings;
    }

    @GetMapping
    public List<ModelView> list() {
        return catalog.models().stream().map(m -> ModelView.of(m, catalog.isAssigned(m.id()))).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ModelView create(@Valid @RequestBody ModelUpsert body) {
        checkExtraParams(body);
        UUID id = catalog.create(input(body));
        settings.recordAudit(actor(), "ai.model.create", null, "id=" + id + " model=" + body.provider() + ":" + body.modelId());
        return view(id);
    }

    @PutMapping("/{id}")
    public ModelView update(@PathVariable UUID id, @Valid @RequestBody ModelUpsert body) {
        checkExtraParams(body);
        AiModelSpec before = catalog.byId(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (catalog.isAssigned(id) && (!body.active() || changesIdentity(before, body))) {
            throw new DomainException(ErrorCode.CONFLICT).withMessageKey("error.ai.model-in-use");
        }
        catalog.update(id, input(body));
        if (before.maxConcurrency() != body.maxConcurrency() || !before.key().equals(body.provider() + ":" + body.modelId().trim())) {
            capacity.reset(before.key());
            breaker.reset(before.key());
        }
        settings.recordAudit(actor(), "ai.model.update", null, "id=" + id + " model=" + body.provider() + ":" + body.modelId() + " active=" + body.active()
                + " cap=" + body.maxConcurrency());
        return view(id);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id) {
        AiModelSpec m = catalog.byId(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (catalog.isAssigned(id)) throw new DomainException(ErrorCode.CONFLICT).withMessageKey("error.ai.model-in-use");
        catalog.delete(id);
        capacity.reset(m.key());
        breaker.reset(m.key());
        settings.recordAudit(actor(), "ai.model.delete", null, "id=" + id + " model=" + m.key());
    }

    @PostMapping("/{id}/test")
    public ModelTestResult test(@PathVariable UUID id) {
        AiModelSpec m = catalog.byId(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        ModelTestResult r = probe.test(m);
        settings.recordAudit(actor(), "ai.model.test", null, "id=" + id + " model=" + m.key() + " ok=" + r.ok() + " ms=" + r.elapsedMs());
        return r;
    }

    private ModelView view(UUID id) {
        return catalog.byId(id).map(m -> ModelView.of(m, catalog.isAssigned(m.id()))).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    /** Un modelo asignado no cambia de tipo; el de Embeddings tampoco de proveedor, id ni dimensiones (el índice usa un solo modelo). */
    private static boolean changesIdentity(AiModelSpec before, ModelUpsert body) {
        if (before.kind() != body.kind()) return true;
        return before.kind() == AiModelSpec.Kind.EMBEDDING
                && (before.provider() != body.provider() || !before.modelId().equals(body.modelId().trim()) || !Objects.equals(before.dimensions(), body.dimensions()));
    }

    private static void checkExtraParams(ModelUpsert b) {
        if (b.extraParams() != null && b.extraParams().size() > MAX_EXTRA_PARAMS) {
            throw new DomainException(ErrorCode.VALIDATION, "extraParams: máximo " + MAX_EXTRA_PARAMS + " parámetros");
        }
    }

    private static ModelInput input(ModelUpsert b) {
        return new ModelInput(b.provider(), b.kind(), b.modelId(), b.label(), b.priceIn(), b.priceOut(), b.priceCached(), b.maxConcurrency(),
                b.supportsJson(), b.dimensions(), b.extraParams() == null ? Map.of() : b.extraParams(), b.active(), b.sortOrder(), b.notes());
    }

    private static UUID actor() { return AuthenticatedPrincipal.current().userId(); }
}
