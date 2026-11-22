package cloud.aulasvirtuales.lms.tenancy.internal.domains;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.DnsLookupException;
import cloud.aulasvirtuales.lms.tenancy.DnsVerifier;
import cloud.aulasvirtuales.lms.tenancy.TenancyProperties;
import cloud.aulasvirtuales.lms.tenancy.internal.HostnamePolicy;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.DomainKind;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: DomainService
 *
 * Administration of the custom domains of the institution in context. A custom domain is born PENDING with a token and becomes VERIFIED
 * when the institution publishes a TXT {@code _aulasvirtuales-verify.HOST} in DNS with the value {@code av-verify=...}. Only a VERIFIED
 * domain has an owner (partial unique index): several institutions may claim the same one unverified. Changes discard the host
 * caches after the commit.
 */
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
    private final TransactionTemplate readTx;
    private final TransactionTemplate writeTx;

    public DomainService(TenantDomainRepository domains, TenantRepository tenants, TenancyProperties props,
                         HostnamePolicy hostnames, DnsVerifier dns, TenantProvisioningService provisioning,
                         TenantResolver resolver, PlatformTransactionManager txManager) {
        this.domains = domains;
        this.tenants = tenants;
        this.props = props;
        this.hostnames = hostnames;
        this.dns = dns;
        this.provisioning = provisioning;
        this.resolver = resolver;
        this.readTx = new TransactionTemplate(txManager);
        this.readTx.setReadOnly(true);
        this.writeTx = new TransactionTemplate(txManager);
    }

    /**
     * Function: list
     *
     * Returns:
     *
     *    The current institution's domains, from the oldest to the most recent.
     */
    @Transactional(readOnly = true)
    public List<DomainView> list() {
        return domains.findByTenantIdOrderByCreatedAt(TenantContext.require()).stream().map(DomainView::of).toList();
    }

    /**
     * Function: addCustom
     *
     * Parameters:
     *
     *    rawHostname - Custom domain as the user typed it.
     *
     * Returns:
     *
     *    The domain created in PENDING state, with its verification token.
     *
     * Throws:
     *
     *    DomainException with {@code DOMAIN_INVALID} if the syntax is invalid or it hangs off the base domain, or {@code DOMAIN_TAKEN} if it is already
     *    verified by another institution or this one already has it.
     */
    public DomainView addCustom(String rawHostname) {
        String hostname = HostNormalizer.normalize(rawHostname);
        String base = props.baseDomain();
        if (!hostnames.isValid(hostname) || hostname.equals(base) || hostname.endsWith("." + base)) {
            throw new DomainException(ErrorCode.DOMAIN_INVALID, rawHostname == null ? "" : rawHostname.trim());
        }
        UUID tenantId = TenantContext.require();
        // Only a VERIFIED domain has an owner: another tenant's unverified claim does not reserve the hostname (each one
        // gets its token and whoever controls the DNS verifies it). This tenant does not repeat a claim it already has either.
        if (domains.findVerifiedByHostname(hostname).isPresent() || domains.existsByTenantIdAndHostname(tenantId, hostname)) {
            throw new DomainException(ErrorCode.DOMAIN_TAKEN, hostname);
        }
        Tenant tenant = tenants.findById(tenantId).orElseThrow(() -> new DomainException(ErrorCode.TENANT_REQUIRED));
        try {
            TenantDomain d = domains.saveAndFlush(TenantDomain.custom(tenant, hostname, provisioning.generateVerificationToken()));
            return DomainView.of(d);
        } catch (DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.DOMAIN_TAKEN, hostname);   // race: this tenant added it between the check and the insert
        }
    }

    /**
     * Function: verify
     *
     * Checks in DNS that the verification TXT contains the token and marks the domain as verified. If it already was, it returns it
     * as is.
     *
     * The DNS query (blocking, with timeouts of several seconds) is made outside any transaction so as not to
     * hold a pool connection: short read, DNS, and short write.
     *
     * Parameters:
     *
     *    id - Domain of the current institution.
     *
     * Returns:
     *
     *    The now verified domain.
     *
     * Throws:
     *
     *    DomainException with {@code DOMAIN_VERIFICATION_FAILED} if the TXT is not there or DNS fails (it stays PENDING), {@code DOMAIN_TAKEN} if
     *    another institution verified it first, or {@code NOT_FOUND} if the domain does not belong to this institution.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public DomainView verify(UUID id) {
        record Pending(String hostname, String token) { }
        UUID tenantId = TenantContext.require();
        Object loaded = readTx.execute(st -> {
            TenantDomain d = owned(id);
            return d.isVerified() ? DomainView.of(d) : new Pending(d.getHostname(), d.getVerificationToken());
        });
        if (loaded instanceof DomainView already) return already;
        Pending p = (Pending) loaded;
        String name = TenantProvisioningService.TXT_PREFIX + p.hostname();
        boolean ok;
        try {
            ok = dns.txtRecords(name).stream().anyMatch(v -> v.trim().equals(p.token()));
        } catch (DnsLookupException e) {
            throw new DomainException(ErrorCode.DOMAIN_VERIFICATION_FAILED, name);   // DNS failure: it stays PENDING
        }
        if (!ok) throw new DomainException(ErrorCode.DOMAIN_VERIFICATION_FAILED, name);   // sigue PENDING
        try {
            return writeTx.execute(st -> {
                TenantDomain d = owned(id);
                if (!d.isVerified()) {
                    d.markVerified();
                    domains.flush();              // the partial unique index decides whether another tenant already verified this hostname
                }
                resolver.evictAfterCommit(tenantId);
                return DomainView.of(d);
            });
        } catch (DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.DOMAIN_TAKEN, p.hostname());   // the hostname is already verified by another tenant
        }
    }

    /**
     * Function: setPrimary
     *
     * Marks a verified domain as primary (the one used in email links) and unmarks the previous one.
     *
     * Parameters:
     *
     *    id - Domain of the current institution.
     *
     * Returns:
     *
     *    The primary domain.
     *
     * Throws:
     *
     *    DomainException with {@code DOMAIN_NOT_VERIFIED} if it is not verified, or {@code CONFLICT} if there was a race with another change.
     */
    public DomainView setPrimary(UUID id) {
        TenantDomain target = owned(id);
        if (!target.isVerified()) throw new DomainException(ErrorCode.DOMAIN_NOT_VERIFIED, target.getHostname());
        for (TenantDomain d : domains.findByTenantIdOrderByCreatedAt(TenantContext.require())) {
            if (d.isPrimary() && !d.getId().equals(target.getId())) d.setPrimary(false);
        }
        try {
            domains.flush();                  // frees the partial unique index before marking the new primary
            target.setPrimary(true);
            domains.flush();
        } catch (DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.CONFLICT);   // race with another setPrimary of the same tenant
        }
        resolver.evictAfterCommit(TenantContext.require());
        return DomainView.of(target);
    }

    /**
     * Function: remove
     *
     * Parameters:
     *
     *    id - Domain of the current institution.
     *
     * Throws:
     *
     *    DomainException with {@code CONFLICT} if it is the primary one or the platform subdomain.
     */
    public void remove(UUID id) {
        TenantDomain d = owned(id);
        if (d.isPrimary() || d.getKind() == DomainKind.SUBDOMAIN) throw new DomainException(ErrorCode.CONFLICT);
        domains.delete(d);
        resolver.evictAfterCommit(TenantContext.require());
    }

    /**
     * Function: isTlsAllowed
     *
     * Decision for the proxy's on-demand TLS: a certificate is only requested for hosts that are ours.
     *
     * Parameters:
     *
     *    rawHostname - Host the TLS connection arrives through.
     *
     * Returns:
     *
     *    true if it is the base domain, a single-level subdomain under it, or a VERIFIED custom domain.
     */
    @Transactional(readOnly = true)
    public boolean isTlsAllowed(String rawHostname) {
        String h = HostNormalizer.normalize(rawHostname);
        if (!hostnames.isValid(h)) return false;
        if (h.equals(props.baseDomain())) return true;
        // Only ONE level under the base domain (<slug>.base): a.b.base would allow unlimited ACME orders through on-demand TLS.
        String suffix = "." + props.baseDomain();
        if (h.endsWith(suffix)) {
            String label = h.substring(0, h.length() - suffix.length());
            return !label.isEmpty() && label.indexOf('.') < 0;
        }
        return domains.findVerifiedByHostname(h).isPresent();
    }

    private TenantDomain owned(UUID id) {
        return domains.findById(id)
                .filter(d -> d.getTenant().getId().equals(TenantContext.require()))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }
}
