package cloud.aulasvirtuales.lms.designer.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Class: DesignerAccessStore
 *
 * The per-institution class designer switch ({@code designer_access}, one row per institution, RLS-scoped). The platform console turns
 * it on or off; an institution with no row has it off. Reads and writes always apply to the institution in the {@link TenantContext}.
 */
@Component
@Transactional
public class DesignerAccessStore {

    private final JdbcClient jdbc;

    public DesignerAccessStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /**
     * Function: isEnabled
     *
     * Whether the class designer is on for the current institution.
     *
     * Returns:
     *
     *    {@code true} only when the institution has a row with the switch on; no row means off.
     */
    @Transactional(readOnly = true)
    public boolean isEnabled() {
        return jdbc.sql("SELECT enabled FROM designer_access WHERE tenant_id = :tenant")
                .param("tenant", TenantContext.require()).query(Boolean.class).optional().orElse(false);
    }

    /**
     * Function: setEnabled
     *
     * Turns the class designer on or off for the current institution, creating its row on first use.
     *
     * Parameters:
     *
     *    enabled - New state of the switch.
     *    actor   - Platform administrator who made the change.
     */
    public void setEnabled(boolean enabled, UUID actor) {
        jdbc.sql("""
                INSERT INTO designer_access (tenant_id, enabled, updated_by)
                VALUES (:tenant, :enabled, :actor)
                ON CONFLICT (tenant_id) DO UPDATE SET enabled = EXCLUDED.enabled, updated_at = now(), updated_by = EXCLUDED.updated_by""")
                .param("tenant", TenantContext.require()).param("enabled", enabled).param("actor", actor).update();
    }
}
