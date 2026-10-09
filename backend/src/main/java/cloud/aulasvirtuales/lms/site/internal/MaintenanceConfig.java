package cloud.aulasvirtuales.lms.site.internal;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.shared.error.ProblemAdvice;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

@Configuration
class MaintenanceConfig {

    /**
     * La cadena de Spring Security tiene orden -100 y {@code TenantContextFilter} HIGHEST_PRECEDENCE+10: este filtro va
     * después de ambos para ver al principal autenticado y la institución resuelta.
     */
    @Bean
    FilterRegistrationBean<MaintenanceFilter> maintenanceFilterRegistration(MaintenanceService maintenance, Permissions permissions,
                                                                            ProblemAdvice problems) {
        FilterRegistrationBean<MaintenanceFilter> bean = new FilterRegistrationBean<>(new MaintenanceFilter(maintenance, permissions, problems));
        bean.setOrder(Ordered.LOWEST_PRECEDENCE - 10);
        return bean;
    }
}
