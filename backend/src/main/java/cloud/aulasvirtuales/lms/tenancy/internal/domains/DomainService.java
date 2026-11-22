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
 * Administración de los dominios propios de la institución en contexto. Un dominio propio nace PENDING con un token y pasa a VERIFIED
 * cuando la institución publica en el DNS un TXT {@code _aulasvirtuales-verify.HOST} con el valor {@code av-verify=...}. Solo un dominio
 * VERIFIED tiene dueño (índice único parcial): varias instituciones pueden reclamar el mismo sin verificar. Los cambios descartan las
 * cachés de host tras el commit.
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
     *    Los dominios de la institución actual, del más antiguo al más reciente.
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
     *    rawHostname - Dominio propio tal como lo escribió el usuario.
     *
     * Returns:
     *
     *    El dominio creado en estado PENDING, con su token de verificación.
     *
     * Throws:
     *
     *    DomainException con {@code DOMAIN_INVALID} si la sintaxis es inválida o cuelga del dominio base, o {@code DOMAIN_TAKEN} si ya
     *    está verificado por otra institución o esta ya lo tiene.
     */
    public DomainView addCustom(String rawHostname) {
        String hostname = HostNormalizer.normalize(rawHostname);
        String base = props.baseDomain();
        if (!hostnames.isValid(hostname) || hostname.equals(base) || hostname.endsWith("." + base)) {
            throw new DomainException(ErrorCode.DOMAIN_INVALID, rawHostname == null ? "" : rawHostname.trim());
        }
        UUID tenantId = TenantContext.require();
        // Solo un dominio VERIFIED tiene dueño: el reclamo sin verificar de otro tenant no reserva el hostname (cada uno
        // recibe su token y lo verifica quien controla el DNS). Este tenant tampoco repite un reclamo que ya tiene.
        if (domains.findVerifiedByHostname(hostname).isPresent() || domains.existsByTenantIdAndHostname(tenantId, hostname)) {
            throw new DomainException(ErrorCode.DOMAIN_TAKEN, hostname);
        }
        Tenant tenant = tenants.findById(tenantId).orElseThrow(() -> new DomainException(ErrorCode.TENANT_REQUIRED));
        try {
            TenantDomain d = domains.saveAndFlush(TenantDomain.custom(tenant, hostname, provisioning.generateVerificationToken()));
            return DomainView.of(d);
        } catch (DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.DOMAIN_TAKEN, hostname);   // carrera: este tenant lo añadió entre la comprobación y el insert
        }
    }

    /**
     * Function: verify
     *
     * Comprueba en el DNS que el TXT de verificación contiene el token y marca el dominio como verificado. Si ya lo estaba lo devuelve
     * tal cual.
     *
     * La consulta DNS (bloqueante, con timeouts de varios segundos) se hace fuera de toda transacción para no
     * retener una conexión del pool: lectura corta, DNS, y escritura corta.
     *
     * Parameters:
     *
     *    id - Dominio de la institución actual.
     *
     * Returns:
     *
     *    El dominio ya verificado.
     *
     * Throws:
     *
     *    DomainException con {@code DOMAIN_VERIFICATION_FAILED} si el TXT no está o el DNS falla (sigue PENDING), {@code DOMAIN_TAKEN} si
     *    otra institución lo verificó antes, o {@code NOT_FOUND} si el dominio no es de esta institución.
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
            throw new DomainException(ErrorCode.DOMAIN_VERIFICATION_FAILED, name);   // fallo de DNS: sigue PENDING
        }
        if (!ok) throw new DomainException(ErrorCode.DOMAIN_VERIFICATION_FAILED, name);   // sigue PENDING
        try {
            return writeTx.execute(st -> {
                TenantDomain d = owned(id);
                if (!d.isVerified()) {
                    d.markVerified();
                    domains.flush();              // el índice único parcial decide si otro tenant ya verificó este hostname
                }
                resolver.evictAfterCommit(tenantId);
                return DomainView.of(d);
            });
        } catch (DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.DOMAIN_TAKEN, p.hostname());   // el hostname ya está verificado por otro tenant
        }
    }

    /**
     * Function: setPrimary
     *
     * Marca un dominio verificado como principal (el que se usa en los enlaces de correo) y desmarca el anterior.
     *
     * Parameters:
     *
     *    id - Dominio de la institución actual.
     *
     * Returns:
     *
     *    El dominio principal.
     *
     * Throws:
     *
     *    DomainException con {@code DOMAIN_NOT_VERIFIED} si no está verificado, o {@code CONFLICT} si hubo una carrera con otro cambio.
     */
    public DomainView setPrimary(UUID id) {
        TenantDomain target = owned(id);
        if (!target.isVerified()) throw new DomainException(ErrorCode.DOMAIN_NOT_VERIFIED, target.getHostname());
        for (TenantDomain d : domains.findByTenantIdOrderByCreatedAt(TenantContext.require())) {
            if (d.isPrimary() && !d.getId().equals(target.getId())) d.setPrimary(false);
        }
        try {
            domains.flush();                  // libera el índice único parcial antes de marcar el nuevo primario
            target.setPrimary(true);
            domains.flush();
        } catch (DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.CONFLICT);   // carrera con otro setPrimary del mismo tenant
        }
        resolver.evictAfterCommit(TenantContext.require());
        return DomainView.of(target);
    }

    /**
     * Function: remove
     *
     * Parameters:
     *
     *    id - Dominio de la institución actual.
     *
     * Throws:
     *
     *    DomainException con {@code CONFLICT} si es el principal o el subdominio de la plataforma.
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
     * Decisión para el TLS bajo demanda del proxy: solo se pide certificado para hosts que son nuestros.
     *
     * Parameters:
     *
     *    rawHostname - Host por el que llega la conexión TLS.
     *
     * Returns:
     *
     *    true si es el dominio base, un subdominio de un solo nivel bajo él, o un dominio propio VERIFIED.
     */
    @Transactional(readOnly = true)
    public boolean isTlsAllowed(String rawHostname) {
        String h = HostNormalizer.normalize(rawHostname);
        if (!hostnames.isValid(h)) return false;
        if (h.equals(props.baseDomain())) return true;
        // Solo UN nivel bajo el dominio base (<slug>.base): a.b.base permitiría órdenes ACME ilimitadas vía TLS bajo demanda.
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
