package cloud.aulasvirtuales.lms.tenancy.internal.web;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.web.PageResponse;
import cloud.aulasvirtuales.lms.tenancy.*;
import cloud.aulasvirtuales.lms.tenancy.internal.TenantAdminService;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/platform/tenants")
public class PlatformTenantController {

    private final TenantAdminService admin;
    private final TenantLookup lookup;
    private final TenantProvisioning provisioning;

    public PlatformTenantController(TenantAdminService admin, TenantLookup lookup, TenantProvisioning provisioning) {
        this.admin = admin;
        this.lookup = lookup;
        this.provisioning = provisioning;
    }

    @GetMapping
    public PageResponse<TenantInfo> list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return PageResponse.of(admin.listAll(PageRequest.of(page, Math.min(size, 200), Sort.by("createdAt").descending())));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public TenantRegistrationResult create(@Valid @RequestBody TenantRegistration body) {
        return provisioning.register(body);
    }

    @GetMapping("/{id}")
    public TenantInfo get(@PathVariable UUID id) {
        return lookup.byId(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    @PostMapping("/{id}/suspend")
    public TenantInfo suspend(@PathVariable UUID id) { return admin.setStatus(id, TenantStatus.SUSPENDED); }

    @PostMapping("/{id}/activate")
    public TenantInfo activate(@PathVariable UUID id) { return admin.setStatus(id, TenantStatus.ACTIVE); }
}
