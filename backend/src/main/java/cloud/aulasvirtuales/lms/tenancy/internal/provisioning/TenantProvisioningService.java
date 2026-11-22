package cloud.aulasvirtuales.lms.tenancy.internal.provisioning;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.mail.EmailLayout;
import cloud.aulasvirtuales.lms.shared.mail.EmailSender;
import cloud.aulasvirtuales.lms.tenancy.*;
import cloud.aulasvirtuales.lms.tenancy.internal.HostnamePolicy;
import cloud.aulasvirtuales.lms.tenancy.internal.SlugPolicy;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.Tenant;
import cloud.aulasvirtuales.lms.tenancy.internal.domain.TenantDomain;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantDomainRepository;
import cloud.aulasvirtuales.lms.tenancy.internal.repo.TenantRepository;
import cloud.aulasvirtuales.lms.tenancy.internal.resolve.HostNormalizer;
import cloud.aulasvirtuales.lms.tenancy.internal.resolve.TenantResolver;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: TenantProvisioningService
 *
 * Alta de una institución en tres fases, sin una transacción única porque los módulos escriben cada uno en la suya.
 *
 * - Fase 0: los {@link TenantInitializer} validan los datos sin escribir nada.
 * - Fase 1: en su propia transacción se crea la institución en estado PENDING (no resuelve por host), su subdominio y, si lo pidió, su
 *   dominio propio con un token de verificación. Solo un dominio VERIFIED tiene dueño, así que reclamar un dominio sin verificar no
 *   bloquea a otra institución. Una carrera entre dos registros termina en {@code SLUG_TAKEN} o {@code DOMAIN_TAKEN}.
 * - Fase 2: se ejecutan los inicializadores en orden y la institución pasa a ACTIVE. Si alguno falla se borra la institución (el borrado
 *   en cascada limpia el resto) y se relanza el error; si ese borrado también falla se registra y queda para limpieza manual.
 *
 * Después, de mejor esfuerzo y sin deshacer nada si falla: se canjea el cupón (si el módulo de cobros lo implementa) y se envía el
 * correo de bienvenida al administrador. Las cachés de host se descartan al terminar.
 */
@Service
public class TenantProvisioningService implements TenantProvisioning {

    private static final Logger log = LoggerFactory.getLogger(TenantProvisioningService.class);
    public static final String TXT_PREFIX = "_aulasvirtuales-verify.";
    public static final String TXT_VALUE_PREFIX = "av-verify=";

    private record Created(UUID tenantId, String subdomainHost, String token) { }

    private final TenantRepository tenants;
    private final TenantDomainRepository domains;
    private final SlugPolicy slugs;
    private final HostnamePolicy hostnames;
    private final TenancyProperties props;
    private final List<TenantInitializer> initializers;
    private final TenantResolver resolver;
    private final EmailSender email;
    private final Messages messages;
    private final ObjectProvider<RegistrationCoupons> coupons;
    private final TransactionTemplate tx;
    private final SecureRandom random = new SecureRandom();

    public TenantProvisioningService(TenantRepository tenants, TenantDomainRepository domains, SlugPolicy slugs,
                                     HostnamePolicy hostnames, TenancyProperties props, List<TenantInitializer> initializers, TenantResolver resolver,
                                     EmailSender email, Messages messages, ObjectProvider<RegistrationCoupons> coupons, PlatformTransactionManager txManager) {
        this.tenants = tenants;
        this.domains = domains;
        this.slugs = slugs;
        this.hostnames = hostnames;
        this.props = props;
        this.initializers = initializers.stream().sorted(Comparator.comparingInt(TenantInitializer::getOrder)).toList();
        this.resolver = resolver;
        this.email = email;
        this.messages = messages;
        this.coupons = coupons;
        this.tx = new TransactionTemplate(txManager);
    }

    @Override
    public boolean isSlugAvailable(String slug) {
        try {
            slugs.validate(slug);
        } catch (DomainException e) {
            return false;
        }
        return !tenants.existsBySlug(slug) && !domains.existsByHostname(slugs.hostnameFor(slug));
    }

    /**
     * Function: generateVerificationToken
     *
     * Returns:
     *
     *    Un valor aleatorio con el prefijo {@link #TXT_VALUE_PREFIX} que la institución debe publicar como TXT para verificar su
     *    dominio propio.
     */
    public String generateVerificationToken() {
        byte[] b = new byte[24];
        random.nextBytes(b);
        return TXT_VALUE_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    @Override
    public TenantRegistrationResult register(TenantRegistration r) {
        String slug = r.slug().trim().toLowerCase(Locale.ROOT);
        slugs.validate(slug);
        String custom = r.customDomain() == null || r.customDomain().isBlank() ? null : HostNormalizer.normalize(r.customDomain());
        String base = props.baseDomain();
        if (custom != null && (!hostnames.isValid(custom) || custom.equals(base) || custom.endsWith("." + base))) {
            throw new DomainException(ErrorCode.DOMAIN_INVALID, r.customDomain().trim());   // ni sintaxis inválida ni colgar del dominio base
        }
        String adminEmail = r.adminEmail().trim();
        String institutionName = r.institutionName().trim();
        String adminDisplayName = r.adminDisplayName().trim();
        String subdomainHost = slugs.hostnameFor(slug);

        // 0) Validación previa de los módulos: nada se escribe si los datos del administrador no son aceptables
        TenantProvisioningContext pre = new TenantProvisioningContext(null, slug, institutionName, r.localeOrDefault(),
                adminEmail, r.adminPassword(), adminDisplayName, subdomainHost);
        for (TenantInitializer init : initializers) init.validate(pre);

        // 1) Registro global (tenant PENDING: no resuelve por host hasta terminar) en su propia transacción
        Created created;
        try {
            created = tx.execute(s -> {
                if (tenants.existsBySlug(slug)) throw new DomainException(ErrorCode.SLUG_TAKEN, slug);
                if (domains.existsByHostname(subdomainHost)) throw new DomainException(ErrorCode.SLUG_TAKEN, slug);
                // Solo un dominio VERIFIED tiene dueño: el reclamo sin verificar de otro tenant no reserva el hostname
                if (custom != null && domains.findVerifiedByHostname(custom).isPresent()) throw new DomainException(ErrorCode.DOMAIN_TAKEN, custom);
                Tenant tenant = new Tenant(slug, institutionName, r.localeOrDefault());
                tenant.setStatus(TenantStatus.PENDING);
                tenants.save(tenant);
                domains.save(TenantDomain.subdomain(tenant, subdomainHost));
                String token = null;
                if (custom != null) {
                    token = generateVerificationToken();
                    domains.save(TenantDomain.custom(tenant, custom, token));
                }
                return new Created(tenant.getId(), subdomainHost, token);
            });
        } catch (DataIntegrityViolationException e) {
            // Carrera entre dos registros: el que pierde choca con la restricción única al insertar
            String cause = e.getMostSpecificCause().getMessage();
            if (cause != null && cause.contains("tenant_domain")) {
                throw new DomainException(ErrorCode.DOMAIN_TAKEN, custom != null ? custom : subdomainHost);
            }
            throw new DomainException(ErrorCode.SLUG_TAKEN, slug);
        }

        // 2) Inicializadores de módulos (cada uno abre su transacción dentro del contexto del tenant) y activación
        TenantProvisioningContext ctx = new TenantProvisioningContext(created.tenantId(), slug, institutionName,
                r.localeOrDefault(), adminEmail, r.adminPassword(), adminDisplayName, created.subdomainHost());
        try {
            for (TenantInitializer init : initializers) init.initialize(ctx);
            tx.executeWithoutResult(s -> tenants.findById(created.tenantId()).orElseThrow().setStatus(TenantStatus.ACTIVE));
        } catch (RuntimeException | Error e) {
            log.warn("Provisioning of tenant {} failed, rolling back: {}", slug, e.toString());
            try {
                tx.executeWithoutResult(s -> tenants.deleteById(created.tenantId()));   // ON DELETE CASCADE limpia el resto
            } catch (RuntimeException cleanupFailure) {
                log.error("Rollback of tenant {} ({}) failed; manual cleanup required", slug, created.tenantId(), cleanupFailure);
                e.addSuppressed(cleanupFailure);
            } finally {
                resolver.evict(created.tenantId());
            }
            throw e;
        }
        resolver.evict(created.tenantId());

        // Cupón de invitación (ADR-0102): de mejor esfuerzo, la institución ya está activa y un código inválido no deshace nada.
        RegistrationCoupons.Granted granted = null;
        if (r.couponCode() != null && !r.couponCode().isBlank()) {
            RegistrationCoupons hook = coupons.getIfAvailable();
            if (hook != null) {
                try {
                    granted = hook.apply(created.tenantId(), ctx.adminUserId(), r.couponCode().trim()).orElse(null);
                } catch (RuntimeException e) {
                    log.warn("Coupon at registration of tenant {} not applied: {}", slug, e.toString());
                }
            }
        }

        String loginUrl = "https://" + created.subdomainHost();
        Locale locale = Locale.forLanguageTag(r.localeOrDefault());
        try {
            email.send(EmailLayout.of(institutionName).lang(locale.toLanguageTag())
                    .preheader(messages.get(locale, "mail.welcome-admin.preheader"))
                    .heading(messages.get(locale, "mail.welcome-admin.heading"))
                    .text(messages.get(locale, "mail.welcome-admin.body", adminDisplayName, institutionName, adminEmail))
                    .action(messages.get(locale, "mail.welcome-admin.action"), loginUrl, messages.get(locale, "mail.layout.fallback"))
                    .note(messages.get(locale, "mail.welcome-admin.note"))
                    .footer(messages.get(locale, "mail.welcome-admin.footer", institutionName))
                    .build(adminEmail, messages.get(locale, "mail.welcome-admin.subject", institutionName)));
        } catch (RuntimeException e) {
            // El tenant ya está activo: el correo de bienvenida es de mejor esfuerzo
            log.error("Welcome email for tenant {} to {} failed", slug, adminEmail, e);
        }

        TenantRegistrationResult.CustomDomainInstructions instructions = custom == null ? null
                : new TenantRegistrationResult.CustomDomainInstructions(custom, "PENDING", TXT_PREFIX + custom, created.token());
        return new TenantRegistrationResult(created.tenantId(), slug, loginUrl, instructions, granted);
    }
}
