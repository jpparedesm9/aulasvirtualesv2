package cloud.aulasvirtuales.lms.support;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Filas de {@code tenant_domain} (tabla global, sin RLS) creadas directamente por los tests de orígenes permitidos. La sincronización lee los
 * dominios propios verificados de TODAS las instituciones: cada test borra los suyos en {@code @AfterEach} con {@link #deleteAll()}.
 */
public final class TenantDomainTestData {

    private final JdbcTemplate jdbc;
    private final List<UUID> created = new ArrayList<>();

    public TenantDomainTestData(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    /** {@code kind} = SUBDOMAIN|CUSTOM; {@code status} = PENDING|VERIFIED|FAILED. */
    public UUID insert(UUID tenantId, String hostname, String kind, String status) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO tenant_domain(id, tenant_id, hostname, kind, is_primary, verification_status, verified_at) "
                + "VALUES (?, ?, ?, ?, false, ?, CASE WHEN ? = 'VERIFIED' THEN now() END)", id, tenantId, hostname, kind, status, status);
        created.add(id);
        return id;
    }

    public void deleteAll() {
        for (UUID id : created) jdbc.update("DELETE FROM tenant_domain WHERE id = ?", id);
        created.clear();
    }

    /** Hostname único y en minúsculas (la tabla lo exige) bajo un dominio propio ficticio. */
    public static String randomHost(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8) + ".campus-ejemplo.edu";
    }
}
