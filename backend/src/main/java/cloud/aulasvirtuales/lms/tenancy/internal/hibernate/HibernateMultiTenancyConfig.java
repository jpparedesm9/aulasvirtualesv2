package cloud.aulasvirtuales.lms.tenancy.internal.hibernate;

import org.hibernate.cfg.AvailableSettings;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Spring Boot 4.1 no cablea {@code CurrentTenantIdentifierResolver} ni {@code MultiTenantConnectionProvider}
 * en Hibernate de forma explícita; sin el proveedor de conexión, {@code app.tenant_id} nunca se fija y la RLS
 * rechaza toda escritura. Se registran ambos aquí.
 */
@Configuration
class HibernateMultiTenancyConfig {

    @Bean
    HibernatePropertiesCustomizer multiTenancyCustomizer(HibernateTenantResolver resolver,
                                                         TenantConnectionProvider connectionProvider) {
        return props -> {
            props.put(AvailableSettings.MULTI_TENANT_IDENTIFIER_RESOLVER, resolver);
            props.put(AvailableSettings.MULTI_TENANT_CONNECTION_PROVIDER, connectionProvider);
        };
    }
}
