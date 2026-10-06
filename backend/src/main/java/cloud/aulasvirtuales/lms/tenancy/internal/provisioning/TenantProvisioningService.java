package cloud.aulasvirtuales.lms.tenancy.internal.provisioning;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.mail.EmailMessage;
import cloud.aulasvirtuales.lms.shared.mail.EmailSender;
import cloud.aulasvirtuales.lms.tenancy.*;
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
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class TenantProvisioningService implements TenantProvisioning {

    private static final Logger log = LoggerFactory.getLogger(TenantProvisioningService.class);
    public static final String TXT_PREFIX = "_aulasvirtuales-verify.";
    public static final String TXT_VALUE_PREFIX = "av-verify=";

    private record Created(UUID tenantId, String subdomainHost, String token) { }

    private final TenantRepository tenants;
    private final TenantDomainRepository domains;
    private final SlugPolicy slugs;
    private final TenancyProperties props;
    private final List<TenantInitializer> initializers;
    private final TenantResolver resolver;
    private final EmailSender email;
    private final Messages messages;
    private final TransactionTemplate tx;
    private final SecureRandom random = new SecureRandom();

    public TenantProvisioningService(TenantRepository tenants, TenantDomainRepository domains, SlugPolicy slugs,
                                     TenancyProperties props, List<TenantInitializer> initializers, TenantResolver resolver,
                                     EmailSender email, Messages messages, PlatformTransactionManager txManager) {
        this.tenants = tenants;
        this.domains = domains;
        this.slugs = slugs;
        this.props = props;
        this.initializers = initializers.stream().sorted(Comparator.comparingInt(TenantInitializer::getOrder)).toList();
        this.resolver = resolver;
        this.email = email;
        this.messages = messages;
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
        if (custom != null && (custom.equals(base) || custom.endsWith("." + base) || !custom.contains("."))) {
            throw new DomainException(ErrorCode.SLUG_INVALID, custom);   // un dominio propio no puede colgar del dominio base
        }

        // 1) Registro global en su propia transacción
        Created created = tx.execute(s -> {
            if (tenants.existsBySlug(slug)) throw new DomainException(ErrorCode.SLUG_TAKEN, slug);
            String host = slugs.hostnameFor(slug);
            if (domains.existsByHostname(host)) throw new DomainException(ErrorCode.SLUG_TAKEN, slug);
            if (custom != null && domains.existsByHostname(custom)) throw new DomainException(ErrorCode.DOMAIN_TAKEN, custom);
            Tenant tenant = tenants.save(new Tenant(slug, r.institutionName().trim(), r.localeOrDefault()));
            domains.save(TenantDomain.subdomain(tenant, host));
            String token = null;
            if (custom != null) {
                token = generateVerificationToken();
                domains.save(TenantDomain.custom(tenant, custom, token));
            }
            return new Created(tenant.getId(), host, token);
        });

        // 2) Inicializadores de módulos (cada uno abre su transacción dentro del contexto del tenant)
        TenantProvisioningContext ctx = new TenantProvisioningContext(created.tenantId(), slug, r.institutionName().trim(),
                r.localeOrDefault(), r.adminEmail().trim(), r.adminPassword(), r.adminDisplayName().trim(), created.subdomainHost());
        try {
            for (TenantInitializer init : initializers) init.initialize(ctx);
        } catch (RuntimeException e) {
            log.warn("Provisioning of tenant {} failed, rolling back: {}", slug, e.toString());
            tx.executeWithoutResult(s -> tenants.deleteById(created.tenantId()));   // ON DELETE CASCADE limpia el resto
            resolver.evict(created.tenantId());
            throw e;
        }
        resolver.evict(created.tenantId());

        String loginUrl = "https://" + created.subdomainHost();
        Locale locale = Locale.forLanguageTag(r.localeOrDefault());
        email.send(new EmailMessage(ctx.adminEmail(),
                messages.get(locale, "mail.welcome-admin.subject", ctx.name()),
                messages.get(locale, "mail.welcome-admin.body", ctx.adminDisplayName(), loginUrl)));

        TenantRegistrationResult.CustomDomainInstructions instructions = custom == null ? null
                : new TenantRegistrationResult.CustomDomainInstructions(custom, "PENDING", TXT_PREFIX + custom, created.token());
        return new TenantRegistrationResult(created.tenantId(), slug, loginUrl, instructions);
    }
}
