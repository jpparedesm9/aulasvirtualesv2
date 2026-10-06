package cloud.aulasvirtuales.lms.tenancy.internal.web;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantProvisioning;
import cloud.aulasvirtuales.lms.tenancy.TenantRegistration;
import cloud.aulasvirtuales.lms.tenancy.TenantRegistrationResult;
import cloud.aulasvirtuales.lms.tenancy.internal.SlugPolicy;
import jakarta.validation.Valid;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/public")
public class RegistrationController {

    private final TenantProvisioning provisioning;
    private final SlugPolicy slugs;

    public RegistrationController(TenantProvisioning provisioning, SlugPolicy slugs) {
        this.provisioning = provisioning;
        this.slugs = slugs;
    }

    private static void requirePlatformHost() {
        if (!TenantContext.isPlatform()) throw new DomainException(ErrorCode.NOT_FOUND);
    }

    @PostMapping("/registrations")
    @ResponseStatus(HttpStatus.CREATED)
    public TenantRegistrationResult register(@Valid @RequestBody TenantRegistration body) {
        requirePlatformHost();
        return provisioning.register(body);
    }

    @GetMapping("/slugs/{slug}/availability")
    public Map<String, Object> availability(@PathVariable String slug) {
        requirePlatformHost();
        String s = slug.trim().toLowerCase(Locale.ROOT);
        boolean available = provisioning.isSlugAvailable(s);
        return Map.of("slug", s, "available", available, "hostname", available ? slugs.hostnameFor(s) : "");
    }
}
