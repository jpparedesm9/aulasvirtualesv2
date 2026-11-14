package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.grading.AttemptGrades;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * La configuración de la actividad ({@code scorm_activity}, 1:1 con su ítem SCORM); RLS forzada. Cada método corre en la transacción en
 * curso (la que lleva {@code app.tenant_id} a la conexión). Las filas de otro curso de la institución se devuelven igual: quien llama
 * compara el curso.
 */
@Component
@Transactional
public class ScormActivityStore {

    /** La configuración con el curso de su ítem. {@code openAt}/{@code closeAt} opcionales; {@code maxAttempts} nulo = ilimitados. */
    public record Config(UUID itemId, UUID courseId, Instant openAt, Instant closeAt, Integer maxAttempts, ScoreMethod scoreMethod,
                         AttemptGrades.Method attemptMethod, BigDecimal maxPoints, CompletionRule completion) { }

    private static final String SELECT = """
            SELECT a.item_id, i.course_id, a.open_at, a.close_at, a.max_attempts, a.score_method, a.attempt_method, a.max_points, a.completion
              FROM scorm_activity a JOIN course_item i ON i.id = a.item_id""";

    private final JdbcClient jdbc;

    ScormActivityStore(JdbcTemplate template) {
        this.jdbc = JdbcClient.create(template);
    }

    /** La fila de configuración con todos los valores por defecto de la columna. */
    public void insert(UUID itemId) {
        jdbc.sql("INSERT INTO scorm_activity (item_id, tenant_id) VALUES (:item, :tenant)")
                .param("item", itemId).param("tenant", TenantContext.require()).update();
    }

    /** La actividad de un ítem SCORM (de cualquier curso de la institución: quien llama compara el curso). */
    @Transactional(readOnly = true)
    public Optional<Config> find(UUID itemId) {
        return jdbc.sql(SELECT + " WHERE a.item_id = :item").param("item", itemId).query(ScormActivityStore::map).optional();
    }

    /**
     * Como {@link #find} y bloquea la actividad hasta el fin de la transacción: serializa las ediciones de la configuración y las altas de
     * paquetes entre sí y con {@code PackageStore} (que bloquea la misma fila al dar de alta un paquete o marcarlo listo).
     */
    public Optional<Config> findForUpdate(UUID itemId) {
        return jdbc.sql(SELECT + " WHERE a.item_id = :item FOR UPDATE OF a").param("item", itemId).query(ScormActivityStore::map).optional();
    }

    public void update(Config c) {
        jdbc.sql("""
                UPDATE scorm_activity SET open_at = :open, close_at = :close, max_attempts = :attempts, score_method = :score,
                       attempt_method = :method, max_points = :points, completion = :completion, updated_at = now()
                 WHERE item_id = :item""")
                .param("open", odt(c.openAt())).param("close", odt(c.closeAt())).param("attempts", c.maxAttempts())
                .param("score", c.scoreMethod().name()).param("method", c.attemptMethod().name()).param("points", c.maxPoints())
                .param("completion", c.completion().name()).param("item", c.itemId()).update();
    }

    /** Actividades del curso que cierran en {@code [from, to)}, por cierre (calendario). */
    @Transactional(readOnly = true)
    public List<Config> closingBetween(UUID courseId, Instant from, Instant to) {
        return jdbc.sql(SELECT + " WHERE i.course_id = :course AND a.close_at >= :from AND a.close_at < :to ORDER BY a.close_at, a.item_id")
                .param("course", courseId).param("from", odt(from)).param("to", odt(to)).query(ScormActivityStore::map).list();
    }

    /** Intentos de la actividad (el personal juega en vista previa, sin intentos: todos son reales). */
    @Transactional(readOnly = true)
    public int attemptsCount(UUID itemId) {
        return jdbc.sql("SELECT count(*) FROM scorm_attempt WHERE item_id = :item").param("item", itemId).query(Integer.class).single();
    }

    /** El paquete (y su ítem) que ya tiene ese {@code .zip}, si lo hay. */
    @Transactional(readOnly = true)
    public Optional<PackageOfAsset> packageOfAsset(UUID assetId) {
        return jdbc.sql("SELECT id, item_id FROM scorm_package WHERE asset_id = :asset ORDER BY created_at LIMIT 1").param("asset", assetId)
                .query((rs, n) -> new PackageOfAsset(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class))).optional();
    }

    /** Un paquete y su actividad. */
    public record PackageOfAsset(UUID packageId, UUID itemId) { }

    private static Config map(ResultSet rs, int n) throws SQLException {
        return new Config(rs.getObject("item_id", UUID.class), rs.getObject("course_id", UUID.class), instant(rs, "open_at"),
                instant(rs, "close_at"), (Integer) rs.getObject("max_attempts"), ScoreMethod.valueOf(rs.getString("score_method")),
                AttemptGrades.Method.valueOf(rs.getString("attempt_method")), rs.getBigDecimal("max_points"),
                CompletionRule.valueOf(rs.getString("completion")));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    private static OffsetDateTime odt(Instant i) {
        return i == null ? null : i.atOffset(ZoneOffset.UTC);
    }
}
