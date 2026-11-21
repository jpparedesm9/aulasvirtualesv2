package cloud.aulasvirtuales.lms.billing.internal;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Perfiles de facturación guardados ({@code billing_profile}, V64). La tabla tiene RLS forzada: cada método es transaccional, que es la
 * transacción que lleva {@code app.tenant_id} a la conexión, así que debe llamarse con la institución en {@code TenantContext}. Además
 * cada consulta filtra por {@code tenant_id} y por ámbito: {@code owner} nulo es el de la institución; uno no nulo, el personal de ese
 * usuario. Los datos van cifrados en {@code data_enc}: este almacén nunca los ve en claro.
 */
@Component
public class BillingProfileStore {

    /** Una fila tal como está guardada; {@code owner} nulo = de la institución. */
    public record Row(UUID id, UUID owner, String label, byte[] dataEnc, boolean isDefault, Instant updatedAt) { }

    private static final String COLUMNS = "id, owner_user_id, label, data_enc, is_default, updated_at";
    /** El ámbito: el {@code CAST} da tipo al parámetro cuando es nulo. */
    private static final String SCOPE = "tenant_id = :tenant AND owner_user_id IS NOT DISTINCT FROM CAST(:owner AS uuid)";
    private static final RowMapper<Row> ROW = (rs, i) -> new Row(rs.getObject("id", UUID.class), rs.getObject("owner_user_id", UUID.class),
            rs.getString("label"), rs.getBytes("data_enc"), rs.getBoolean("is_default"), rs.getObject("updated_at", OffsetDateTime.class).toInstant());

    private final JdbcClient jdbc;

    public BillingProfileStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /**
     * Serializa las escrituras de un ámbito hasta el final de la transacción: el tope de 5 y el predeterminado único se comprueban y se
     * escriben sin que otra petición del mismo ámbito se cuele entre medias.
     */
    @Transactional
    public void lockScope(UUID tenantId, UUID owner) {
        String key = "billing-profile:" + tenantId + ":" + (owner == null ? "institution" : owner);
        jdbc.sql("SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))) l").param("key", key).query(Integer.class).single();
    }

    /** Los del ámbito: el predeterminado primero y luego del más reciente al más antiguo. */
    @Transactional(readOnly = true)
    public List<Row> list(UUID tenantId, UUID owner) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM billing_profile WHERE " + SCOPE + " ORDER BY is_default DESC, updated_at DESC, id")
                .param("tenant", tenantId).param("owner", owner).query(ROW).list();
    }

    @Transactional(readOnly = true)
    public int count(UUID tenantId, UUID owner) {
        return jdbc.sql("SELECT count(*) FROM billing_profile WHERE " + SCOPE).param("tenant", tenantId).param("owner", owner).query(Integer.class).single();
    }

    /** La fila de esta institución, de cualquier ámbito: quien llama decide si el usuario puede verla. */
    @Transactional(readOnly = true)
    public Optional<Row> find(UUID tenantId, UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM billing_profile WHERE tenant_id = :tenant AND id = :id")
                .param("tenant", tenantId).param("id", id).query(ROW).optional();
    }

    /** Desmarca el predeterminado del ámbito (antes de marcar otro: el índice único parcial no admite dos). */
    @Transactional
    public void clearDefault(UUID tenantId, UUID owner) {
        jdbc.sql("UPDATE billing_profile SET is_default = false WHERE " + SCOPE + " AND is_default")
                .param("tenant", tenantId).param("owner", owner).update();
    }

    /** Alta con el consentimiento de {@code consentBy} en este instante. */
    @Transactional
    public void insert(UUID tenantId, UUID id, UUID owner, String label, byte[] dataEnc, boolean isDefault, UUID consentBy) {
        jdbc.sql("""
                INSERT INTO billing_profile (id, tenant_id, owner_user_id, label, data_enc, is_default, consent_at, consent_by, updated_by)
                VALUES (:id, :tenant, :owner, :label, :data, :isDefault, now(), :by, :by)""")
                .param("id", id).param("tenant", tenantId).param("owner", owner).param("label", label).param("data", dataEnc)
                .param("isDefault", isDefault).param("by", consentBy).update();
    }

    /** Cambia etiqueta y datos (el consentimiento se conserva); {@code makeDefault} solo marca, nunca desmarca. */
    @Transactional
    public boolean update(UUID tenantId, UUID id, String label, byte[] dataEnc, boolean makeDefault, UUID updatedBy) {
        return jdbc.sql("""
                UPDATE billing_profile SET label = :label, data_enc = :data, is_default = is_default OR :makeDefault, updated_at = now(), updated_by = :by
                 WHERE tenant_id = :tenant AND id = :id""")
                .param("label", label).param("data", dataEnc).param("makeDefault", makeDefault).param("by", updatedBy)
                .param("tenant", tenantId).param("id", id).update() > 0;
    }

    @Transactional
    public boolean delete(UUID tenantId, UUID id) {
        return jdbc.sql("DELETE FROM billing_profile WHERE tenant_id = :tenant AND id = :id").param("tenant", tenantId).param("id", id).update() > 0;
    }

    /** Marca como predeterminado el de {@code updated_at} más reciente del ámbito, si queda alguno. */
    @Transactional
    public void promoteNewest(UUID tenantId, UUID owner) {
        jdbc.sql("""
                UPDATE billing_profile SET is_default = true
                 WHERE id = (SELECT id FROM billing_profile WHERE %s ORDER BY updated_at DESC, id LIMIT 1)""".formatted(SCOPE))
                .param("tenant", tenantId).param("owner", owner).update();
    }
}
