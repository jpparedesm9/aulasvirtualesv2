package cloud.aulasvirtuales.lms.auth.internal.sso;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Lee y escribe el ingreso con Google y Microsoft de la institución en contexto ({@link TenantContext}) sobre {@code tenant_auth_method}
 * (RLS forzada: cada método es transaccional, que es la transacción que lleva app.tenant_id a la conexión).
 * El JSON de {@code config} es {@code {"signup": "...", "domains": [...]}}; sin fila, el proveedor está deshabilitado.
 */
@Component
public class TenantSignInStore {

    private static final String PROVIDERS = "('google', 'microsoft')";

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public TenantSignInStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public List<TenantSignInConfig> list() {
        return jdbc.query("SELECT method_code, enabled, position, config::text FROM tenant_auth_method WHERE method_code IN " + PROVIDERS
                + " ORDER BY position, method_code", (rs, i) -> map(rs.getString(1), rs.getBoolean(2), rs.getInt(3), rs.getString(4)));
    }

    @Transactional(readOnly = true)
    public Optional<TenantSignInConfig> find(String provider) {
        return jdbc.query("SELECT method_code, enabled, position, config::text FROM tenant_auth_method WHERE method_code = ? AND method_code IN "
                        + PROVIDERS, (rs, i) -> map(rs.getString(1), rs.getBoolean(2), rs.getInt(3), rs.getString(4)), provider)
                .stream().findFirst();
    }

    /** Crea o reemplaza la configuración del proveedor en la institución en contexto. */
    @Transactional
    public void save(TenantSignInConfig c) {
        UUID tenantId = TenantContext.require();
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("signup", c.signup().name());
        config.put("domains", c.domains());
        jdbc.update("""
                INSERT INTO tenant_auth_method (id, tenant_id, method_code, enabled, position, config)
                VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb))
                ON CONFLICT (tenant_id, method_code)
                DO UPDATE SET enabled = EXCLUDED.enabled, position = EXCLUDED.position, config = EXCLUDED.config""",
                UUID.randomUUID(), tenantId, c.provider(), c.enabled(), c.position(), json.writeValueAsString(config));
    }

    private TenantSignInConfig map(String provider, boolean enabled, int position, String config) {
        TenantSignInConfig.Signup signup = TenantSignInConfig.Signup.ANYONE;
        List<String> domains = new ArrayList<>();
        try {
            JsonNode node = json.readTree(config == null ? "{}" : config);
            String s = node.path("signup").asString(null);
            if (s != null) signup = TenantSignInConfig.Signup.valueOf(s);
            node.path("domains").forEach(d -> domains.add(d.asString()));
        } catch (JacksonException | IllegalArgumentException e) {
            // config ilegible: NONE y sin dominios (nunca abre altas que nadie configuró a propósito)
            signup = TenantSignInConfig.Signup.NONE;
            domains.clear();
        }
        return new TenantSignInConfig(provider, enabled, position, signup, domains);
    }
}
