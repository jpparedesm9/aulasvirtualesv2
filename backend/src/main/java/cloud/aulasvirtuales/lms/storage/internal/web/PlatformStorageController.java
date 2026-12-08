package cloud.aulasvirtuales.lms.storage.internal.web;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.storage.ExtraCorsOrigins;
import cloud.aulasvirtuales.lms.storage.Storage;
import cloud.aulasvirtuales.lms.storage.internal.StorageConfigProvider;
import cloud.aulasvirtuales.lms.storage.internal.StorageProbe;
import cloud.aulasvirtuales.lms.storage.internal.StorageProperties;
import cloud.aulasvirtuales.lms.storage.internal.web.StorageSettingsDtos.StorageUpdate;
import cloud.aulasvirtuales.lms.storage.internal.web.StorageSettingsDtos.StorageView;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.model.S3Exception;

@RestController
@RequestMapping("/api/platform/settings/storage")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformStorageController {

    private final PlatformSettings settings;
    private final StorageConfigProvider config;
    private final StorageProbe probe;
    private final Storage storage;
    private final ExtraCorsOrigins extraOrigins;

    public PlatformStorageController(PlatformSettings settings, StorageConfigProvider config, StorageProbe probe,
                                     Storage storage, ExtraCorsOrigins extraOrigins) {
        this.settings = settings;
        this.config = config;
        this.probe = probe;
        this.storage = storage;
        this.extraOrigins = extraOrigins;
    }

    @GetMapping
    public StorageView get() {
        return new StorageView(settings.view(SettingKeys.STORAGE), config.current().isConfigured());
    }

    /**
     * Function: update
     *
     * Saves the storage connection. A configuration whose resulting endpoint is set is saved only if it passes the capability
     * probe's required steps, and the conditional PUT the probe detected is saved with it. A save that leaves the endpoint blank
     * (blanking the connection) is saved without probing and also clears the stored conditional PUT.
     *
     * Parameters:
     *
     *    body - Proposed values; a blank secret keeps the stored one, a blank non-secret falls back to the environment.
     *
     * Returns:
     *
     *    The storage view after saving.
     *
     * Throws:
     *
     *    DomainException with {@code VALIDATION} for an invalid value, or with the property {@code step} (first failed required
     *    step) when the probe fails; nothing is saved then. The step's detailed message is available through «Probar».
     */
    @PutMapping
    public StorageView update(@Valid @RequestBody StorageUpdate body) {
        Map<String, String> values = new LinkedHashMap<>(body.toValues());
        values.forEach(settings::validate);   // before probing: never point the probe at an unsafe endpoint
        StorageProperties proposed = config.preview(values);   // exactly what the save below would leave in force
        if (proposed.endpoint() == null || proposed.endpoint().isBlank()) {
            // blanking: no endpoint to probe; the detected conditional PUT goes too, so the environment default applies again
            values.put(SettingKeys.STORAGE_CONDITIONAL_PUT, "");
        } else {
            StorageProbe.ProbeResult r = probe.probe(proposed);
            if (!r.ok()) {
                StorageProbe.StepResult failed = firstFailed(r);
                String step = failed == null ? "roundtrip" : failed.step();
                throw new DomainException(ErrorCode.VALIDATION, "La conexión no superó la prueba «" + step + "»").withProperty("step", step);
            }
            values.put(SettingKeys.STORAGE_CONDITIONAL_PUT, r.conditionalPut() ? "on" : "off");
        }
        settings.update(actor(), values);
        return get();
    }

    /**
     * Function: test
     *
     * Runs the capability probe against the configuration that saving the same body would leave in force (the one in force when
     * there is no body), without saving it. The audit records
     * whether it passed, the first failed step and the time; never a message.
     */
    @PostMapping("/test")
    public StorageProbe.ProbeResult test(@Valid @RequestBody(required = false) StorageUpdate body) {
        if (body != null) body.toValues().forEach(settings::validate);
        StorageProperties proposed = config.preview(body == null ? Map.of() : body.toValues());
        StorageProbe.ProbeResult r = probe.probe(proposed);
        StorageProbe.StepResult failed = firstFailed(r);
        settings.recordAudit(actor(), "storage.test", null,
                "ok=" + r.ok() + (failed == null ? "" : " step=" + failed.step()) + " ms=" + r.elapsedMs());
        return r;
    }

    private static StorageProbe.StepResult firstFailed(StorageProbe.ProbeResult r) {
        return r.steps().stream().filter(s -> s.required() && s.outcome() != StorageProbe.Outcome.OK).findFirst().orElse(null);
    }

    /** The CORS rule includes the verified custom domains (spec §3.8): preparing the bucket no longer drops them. */
    @PostMapping("/prepare")
    public Map<String, String> prepare() {
        try {
            String mode = storage.prepareBucketCors(extraOrigins.origins());
            settings.recordAudit(actor(), "storage.prepare_bucket", null, "cors=" + mode);
            return Map.of("cors", mode);
        } catch (SdkException e) {
            String reason = e instanceof S3Exception s3 ? "http=" + s3.statusCode() : e.getClass().getSimpleName();
            settings.recordAudit(actor(), "storage.prepare_bucket", null, "failed " + reason);
            // The reason travels as the message argument: without a key of its own the generic validation text dropped it.
            throw new DomainException(ErrorCode.VALIDATION, reason).withMessageKey("error.storage.cors-failed");
        }
    }

    /** Exact STORAGE_ORIGINS value the public Worker must carry (its CSP does not update itself). */
    @GetMapping("/origins")
    public Map<String, String> origins() {
        StorageProperties p = config.current();
        Set<String> origins = new LinkedHashSet<>();
        addOrigin(origins, p.endpoint());
        addOrigin(origins, p.publicBaseUrl());
        return Map.of("storageOrigins", String.join(" ", origins));
    }

    private static void addOrigin(Set<String> out, String url) {
        if (url == null || url.isBlank()) return;
        URI u = URI.create(url);
        if (u.getScheme() == null || u.getHost() == null) return;
        out.add(u.getScheme() + "://" + u.getHost() + (u.getPort() == -1 ? "" : ":" + u.getPort()));
    }

    private static UUID actor() {
        return AuthenticatedPrincipal.current().userId();
    }
}
