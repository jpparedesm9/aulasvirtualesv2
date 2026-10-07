package cloud.aulasvirtuales.lms.theming.internal;

import cloud.aulasvirtuales.lms.tenancy.TenantInitializer;
import cloud.aulasvirtuales.lms.tenancy.TenantProvisioningContext;
import org.springframework.stereotype.Component;

@Component
public class ThemingTenantInitializer implements TenantInitializer {
    private final ThemeService themes;
    public ThemingTenantInitializer(ThemeService themes) { this.themes = themes; }

    @Override public int getOrder() { return 30; }

    @Override
    public void initialize(TenantProvisioningContext ctx) { themes.initializeTenant(ctx.tenantId()); }
}
