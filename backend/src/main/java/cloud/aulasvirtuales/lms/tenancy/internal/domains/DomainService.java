package cloud.aulasvirtuales.lms.tenancy.internal.domains;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.DnsVerifier;
import cloud.aulasvirtuales.lms.tenancy.TenancyProperties;
import cloud.aulasvirtuales.lms.tenancy.internal.HostnamePolicy;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.TenantDomain;
import cloud.aulasvirtuales.lms.tenancy.internal.provisioning.TenantProvisioningService;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantDomainRepository;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import cloud.aulasvirtuales.lms.tenancy.internal.resolve.HostNormalizer;
import cloud.aulasvirtuales.lms.tenancy.internal.resolve.TenantResolver;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class DomainService {

    private final TenantDomainRepository domains;
    private final TenantRepository tenants;
    private final TenancyProperties props;
    private final HostnamePolicy hostnames;
    private final DnsVerifier dns;
    private final TenantProvisioningService provisioning;
    private final TenantResolver resolver;

    public DomainService(TenantDomainRepository domains, TenantRepository tenants, TenancyProperties props,
                         HostnamePolicy hostnames, DnsVerifier dns, TenantProvisioningService provisioning,
                         TenantResolver resolver) {
        this.domains = domains;
        this.tenants = tenants;
        this.props = props;
        this.hostnames = hostnames;
        this.dns = dns;
        this.provisioning = provisioning;
        this.resolver = resolver;
    }

    @Transactional(readOnly = true)
    public List<DomainView> list() {
        return domains.findByTenantIdOrderByCreatedAt(TenantContext.require()).stream().map(DomainView::of).toList();
    }

    public DomainView addCustom(String rawHostname) {
        String hostname = HostNormalizer.normalize(rawHostname);
        String base = props.baseDomain();
        if (!hostnames.isValid(hostname) || hostname.equals(base) || hostname.endsWith("." + base)) {
            throw new DomainException(ErrorCode.DOMAIN_INVALID, rawHostname == null ? "" : rawHostname.trim());
        }
        if (domains.existsByHostname(hostname)) throw new DomainException(ErrorCode.DOMAIN_TAKEN, hostname);
        Tenant tenant = tenants.findById(TenantContext.require()).orElseThrow(() -> new DomainException(ErrorCode.TENANT_REQUIRED));
        try {
            TenantDomain d = domains.saveAndFlush(TenantDomain.custom(tenant, hostname, provisioning.generateVerificationToken()));
            return DomainView.of(d);
        } catch (DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.DOMAIN_TAKEN, hostname);   // carrera: otro tenant lo registró entre la comprobación y el insert
        }
    }

    public DomainView verify(UUID id) {
        TenantDomain d = owned(id);
        if (d.isVerified()) return DomainView.of(d);
        String name = TenantProvisioningService.TXT_PREFIX + d.getHostname();
        boolean ok = dns.txtRecords(name).stream().anyMatch(v -> v.trim().equals(d.getVerificationToken()));
        if (!ok) throw new DomainException(ErrorCode.DOMAIN_VERIFICATION_FAILED, name);   // sigue PENDING
        d.markVerified();
        resolver.evict(TenantContext.require());
        return DomainView.of(d);
    }

    public DomainView setPrimary(UUID id) {
        TenantDomain target = owned(id);
        if (!target.isVerified()) throw new DomainException(ErrorCode.DOMAIN_NOT_VERIFIED, target.getHostname());
        for (TenantDomain d : domains.findByTenantIdOrderByCreatedAt(TenantContext.require())) {
            if (d.isPrimary() && !d.getId().equals(target.getId())) d.setPrimary(false);
        }
        domains.flush();                      // libera el índice único parcial antes de marcar el nuevo primario
        target.setPrimary(true);
        resolver.evict(TenantContext.require());
        return DomainView.of(target);
    }

    public void remove(UUID id) {
        TenantDomain d = owned(id);
        if (d.isPrimary()) throw new DomainException(ErrorCode.CONFLICT);
        domains.delete(d);
        resolver.evict(TenantContext.require());
    }

    @Transactional(readOnly = true)
    public boolean isTlsAllowed(String rawHostname) {
        String h = HostNormalizer.normalize(rawHostname);
        if (h.isEmpty()) return false;
        if (h.equals(props.baseDomain()) || h.endsWith("." + props.baseDomain())) return true;
        return domains.findByHostname(h).map(TenantDomain::isVerified).orElse(false);
    }

    private TenantDomain owned(UUID id) {
        return domains.findById(id)
                .filter(d -> d.getTenant().getId().equals(TenantContext.require()))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }
}
