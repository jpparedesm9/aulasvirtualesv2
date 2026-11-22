package cloud.aulasvirtuales.lms.identity.internal;

import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.security.PasswordPolicy;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantInitializer;
import cloud.aulasvirtuales.lms.tenancy.TenantProvisioningContext;
import org.springframework.stereotype.Component;

/**
 * Class: IdentityTenantInitializer
 *
 * Paso del aprovisionamiento (orden 10, el primero) que valida la contraseña del administrador con las reglas por defecto y crea su
 * cuenta en la institución nueva. Su usuario es la parte local del correo (solo {@code [a-z0-9._-]}) o {@code admin} si queda vacía. Deja
 * el id del administrador en el contexto para los inicializadores posteriores.
 */
@Component
public class IdentityTenantInitializer implements TenantInitializer {

    private final UserAccounts accounts;
    private final PasswordPolicy passwordPolicy;

    public IdentityTenantInitializer(UserAccounts accounts, PasswordPolicy passwordPolicy) {
        this.accounts = accounts;
        this.passwordPolicy = passwordPolicy;
    }

    @Override
    public int getOrder() { return 10; }

    @Override
    public void validate(TenantProvisioningContext ctx) {
        passwordPolicy.validate(ctx.adminPassword(), PasswordPolicy.PolicyRules.DEFAULT);
    }

    @Override
    public void initialize(TenantProvisioningContext ctx) {
        String local = ctx.adminEmail().substring(0, ctx.adminEmail().indexOf('@')).toLowerCase().replaceAll("[^a-z0-9._-]", "");
        // The account format requires 3 to 64 characters: a shorter local part falls back to "admin" and a longer one is cut.
        String username = local.length() < 3 ? "admin" : local.substring(0, Math.min(local.length(), 64));
        var admin = TenantContext.runAs(ctx.tenantId(), () -> accounts.create(
                new NewUser(username, ctx.adminEmail(), ctx.adminDisplayName(), ctx.adminPassword(), ctx.defaultLocale())));
        ctx.adminUserId(admin.id());
    }
}
