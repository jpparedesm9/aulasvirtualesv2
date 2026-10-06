package cloud.aulasvirtuales.lms.tenancy.internal.web;

import cloud.aulasvirtuales.lms.tenancy.internal.domains.DomainService;
import cloud.aulasvirtuales.lms.tenancy.internal.domains.DomainView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenant/domains")
@PreAuthorize("@perm.has('tenant:domains:manage')")
public class TenantDomainController {

    public record AddDomain(@NotBlank(message = "{validation.required}") String hostname) { }

    private final DomainService domains;

    public TenantDomainController(DomainService domains) {
        this.domains = domains;
    }

    @GetMapping
    public List<DomainView> list() { return domains.list(); }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public DomainView add(@Valid @RequestBody AddDomain body) { return domains.addCustom(body.hostname()); }

    @PostMapping("/{id}/verify")
    public DomainView verify(@PathVariable UUID id) { return domains.verify(id); }

    @PostMapping("/{id}/primary")
    public DomainView primary(@PathVariable UUID id) { return domains.setPrimary(id); }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable UUID id) { domains.remove(id); }
}
