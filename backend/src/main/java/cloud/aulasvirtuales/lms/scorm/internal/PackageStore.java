package cloud.aulasvirtuales.lms.scorm.internal;

import cloud.aulasvirtuales.lms.scorm.internal.pkg.Manifest;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.ManifestNode;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.PackageFailure;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.ScoKind;
import cloud.aulasvirtuales.lms.scorm.internal.pkg.ScormVersion;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Los paquetes de una actividad ({@code scorm_package}) y su árbol de módulos ({@code scorm_sco}); RLS forzada. Cada método corre en una
 * transacción (la que lleva {@code app.tenant_id} a la conexión), propia o la del llamante.
 *
 * <p><b>Vigente y reemplazo.</b> Hay como mucho un paquete vigente por actividad ({@code is_current}). Un <i>reemplazo pendiente</i> es
 * un paquete que no es vigente y no fue reemplazado ({@code NOT is_current AND superseded_at IS NULL}): al quedar {@code READY} pasa a
 * ser el vigente y el anterior queda con {@code superseded_at}. Un paquete ya reemplazado nunca vuelve a ser vigente (ni al reprocesarlo
 * tras una restauración).
 *
 * <p><b>Reclamo.</b> El trabajo de fondo reclama un paquete con una concesión ({@code claimed_at}, que renueva mientras trabaja) y una
 * ficha ({@code claim_token}); renovar y marcar el paquete exige la ficha, así que un dueño desplazado (su concesión venció y otra réplica
 * lo reclamó) ya no puede tocarlo. Tras {@link #MAX_CLAIMS} reclamos sin terminar el paquete se da por venenoso.
 *
 * <p><b>Bytes.</b> {@code unzipped_bytes} cuenta en la cuota mientras el paquete está {@code PROCESSING} (lo declarado, reservado al
 * empezar a descomprimir) o {@code READY} (lo real); al reencolar, fallar o quedar no disponible vuelve a cero.
 */
@Component
@Transactional
public class PackageStore {

    public record PackageRow(UUID id, UUID itemId, UUID assetId, ScormVersion version, String status, String failureReason, boolean current,
                             String title, long unzippedBytes, int fileCount, Instant createdAt, Instant readyAt, Instant supersededAt) { }

    /** Un paquete reclamado y la ficha de ese reclamo: renovar y marcar el paquete exige la ficha (un dueño desplazado ya no puede). */
    public record Claim(UUID packageId, UUID token) { }

    /** Reclamos sin terminar tras los que un paquete se da por venenoso y falla con {@code storage}. */
    public static final int MAX_CLAIMS = 3;

    public record ScoRow(UUID id, UUID packageId, String identifier, UUID parentId, int position, String title, ScoKind kind, String href,
                         String parameters, BigDecimal masteryScore, BigDecimal completionThreshold, BigDecimal scaledPassingScore,
                         String launchData) { }

    private static final String PACKAGE = """
            SELECT id, item_id, asset_id, version, status, failure_reason, is_current, title, unzipped_bytes, file_count, created_at, ready_at,
                   superseded_at
              FROM scorm_package""";

    private static final String SCO = """
            SELECT id, package_id, identifier, parent_id, position, title, kind, href, parameters, mastery_score, completion_threshold,
                   scaled_passing_score, launch_data
              FROM scorm_sco""";

    /** Un paquete reemplazado sin intentos ya no se procesa: solo espera al barrido. */
    private static final String WORTH_PROCESSING = """
            (p.superseded_at IS NULL OR EXISTS (SELECT 1 FROM scorm_attempt a WHERE a.package_id = p.id))""";

    private final JdbcClient jdbc;
    private final JdbcTemplate template;

    PackageStore(JdbcTemplate template) {
        this.template = template;
        this.jdbc = JdbcClient.create(template);
    }

    // ------------------------------------------------------------------ alta y reclamo

    /**
     * Un paquete nuevo en {@code PROCESSING} con su {@code .zip}. Antes, en la misma transacción y con la actividad bloqueada:
     * <ul>
     *   <li>un reemplazo pendiente anterior queda reemplazado (solo hay uno pendiente a la vez: gana la última subida);</li>
     *   <li>con {@code current}, el vigente anterior que no está {@code READY} ({@code UNAVAILABLE}, {@code PROCESSING} o {@code FAILED},
     *       con o sin intentos) deja de serlo; si el vigente está {@code READY}, {@link IllegalStateException}: la subida es un reemplazo.</li>
     * </ul>
     */
    public UUID insertProcessing(UUID itemId, UUID assetId, boolean current, UUID createdBy) {
        lockActivity(itemId);
        jdbc.sql("UPDATE scorm_package SET superseded_at = now() WHERE item_id = :item AND NOT is_current AND superseded_at IS NULL")
                .param("item", itemId).update();
        if (current) {
            Optional<String> status = jdbc.sql("SELECT status FROM scorm_package WHERE item_id = :item AND is_current")
                    .param("item", itemId).query(String.class).optional();
            if (status.filter("READY"::equals).isPresent()) {
                throw new IllegalStateException("the activity already has a READY current package: upload a replacement");
            }
            jdbc.sql("UPDATE scorm_package SET is_current = false, superseded_at = now() WHERE item_id = :item AND is_current")
                    .param("item", itemId).update();
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO scorm_package(id, tenant_id, item_id, asset_id, status, is_current, created_by)
                VALUES (:id, :tenant, :item, :asset, 'PROCESSING', :current, :createdBy)""")
                .param("id", id).param("tenant", TenantContext.require()).param("item", itemId).param("asset", assetId)
                .param("current", current).param("createdBy", createdBy).update();
        return id;
    }

    /**
     * Reclama el paquete en proceso más antiguo cuya concesión no esté vigente ({@code claimed_at} anterior a {@code now − lease}), con
     * {@code FOR UPDATE SKIP LOCKED}: dos réplicas nunca toman el mismo. {@code now} es la hora real del reclamo (quien llama no reutiliza
     * la de una pasada larga). Deja una ficha nueva (el dueño anterior, si lo había, queda desplazado) y cuenta el reclamo. Salta los
     * reemplazados sin intentos (solo esperan al barrido) y los que ya agotaron {@link #MAX_CLAIMS} (ver {@link #failExhausted}).
     */
    public Optional<Claim> claimNext(Instant now, Duration lease) {
        UUID token = UUID.randomUUID();
        return jdbc.sql("""
                UPDATE scorm_package SET claimed_at = :now, claim_token = :token, claim_count = claim_count + 1
                 WHERE id = (SELECT p.id FROM scorm_package p
                              WHERE p.status = 'PROCESSING' AND (p.claimed_at IS NULL OR p.claimed_at < :expired)
                                AND p.claim_count < :max AND %s
                              ORDER BY p.created_at, p.id
                              LIMIT 1
                              FOR UPDATE SKIP LOCKED)
                RETURNING id""".formatted(WORTH_PROCESSING))
                .param("now", ts(now)).param("token", token).param("expired", ts(now.minus(lease))).param("max", MAX_CLAIMS)
                .query(UUID.class).optional().map(id -> new Claim(id, token));
    }

    /** Como {@link #claimNext} pero de ese paquete (si está en proceso y sin concesión vigente). */
    public Optional<Claim> claim(UUID id, Instant now, Duration lease) {
        UUID token = UUID.randomUUID();
        int n = jdbc.sql("""
                UPDATE scorm_package SET claimed_at = :now, claim_token = :token, claim_count = claim_count + 1
                 WHERE id = :id AND status = 'PROCESSING' AND (claimed_at IS NULL OR claimed_at < :expired)""")
                .param("now", ts(now)).param("token", token).param("id", id).param("expired", ts(now.minus(lease))).update();
        return n > 0 ? Optional.of(new Claim(id, token)) : Optional.empty();
    }

    /**
     * Paquetes venenosos: los que siguen en proceso tras {@link #MAX_CLAIMS} reclamos cuya concesión ya venció (la réplica murió a mitad,
     * p. ej. por falta de memoria) pasan a {@code FAILED} con {@code storage}. Devuelve sus ids para borrar lo que hubieran escrito.
     */
    public List<UUID> failExhausted(Instant now, Duration lease) {
        return jdbc.sql("""
                UPDATE scorm_package SET status = 'FAILED', failure_reason = 'storage', unzipped_bytes = 0, file_count = 0, claimed_at = NULL,
                       claim_token = NULL
                 WHERE status = 'PROCESSING' AND claim_count >= :max AND (claimed_at IS NULL OR claimed_at < :expired)
                RETURNING id""").param("max", MAX_CLAIMS).param("expired", ts(now.minus(lease))).query(UUID.class).list();
    }

    // ------------------------------------------------------------------ estados

    /**
     * Renueva la concesión de un paquete que se sigue procesando (un {@code .zip} grande puede tardar): así otra réplica no lo reclama
     * mientras esta trabaja. {@code false} si ya no es el dueño (otro lo reclamó, se borró o ya no está en proceso): debe parar.
     */
    public boolean renewClaim(Claim claim, Instant now) {
        return jdbc.sql("UPDATE scorm_package SET claimed_at = :now WHERE id = :id AND status = 'PROCESSING' AND claim_token = :token")
                .param("now", ts(now)).param("id", claim.packageId()).param("token", claim.token()).update() > 0;
    }

    /** Empieza a descomprimir: reserva en la cuota lo declarado. {@code false} si ya no es el dueño. */
    public boolean markExtracting(Claim claim, long declaredBytes) {
        return jdbc.sql("UPDATE scorm_package SET unzipped_bytes = :bytes WHERE id = :id AND status = 'PROCESSING' AND claim_token = :token")
                .param("bytes", declaredBytes).param("id", claim.packageId()).param("token", claim.token()).update() > 0;
    }

    /**
     * Paquete listo: escribe sus módulos y lo marca {@code READY} con los bytes reales; si era un reemplazo pendiente, lo hace vigente y
     * pone {@code superseded_at} al anterior, todo en una transacción. Los módulos se actualizan por {@code identifier} conservando su id
     * (tras una restauración ya existen y el seguimiento los referencia); los que el manifiesto ya no trae se borran si nadie los
     * referencia. Devuelve {@code false} sin tocar nada si el paquete ya no existe, no está {@code PROCESSING} (p. ej. se borró el ítem
     * mientras se procesaba) o la ficha no es la del reclamo vigente.
     */
    public boolean markReady(Claim claim, Manifest m, long unzippedBytes, int fileCount, Instant now) {
        UUID id = claim.packageId();
        Optional<UUID> item = jdbc.sql("SELECT item_id FROM scorm_package WHERE id = :id").param("id", id).query(UUID.class).optional();
        if (item.isEmpty()) return false;
        lockActivity(item.get());
        record Locked(boolean current, Instant supersededAt, String status, UUID token) { }
        Optional<Locked> locked = jdbc.sql("SELECT is_current, superseded_at, status, claim_token FROM scorm_package WHERE id = :id FOR UPDATE")
                .param("id", id).query((rs, n) -> new Locked(rs.getBoolean(1), instant(rs, 2), rs.getString(3), rs.getObject(4, UUID.class)))
                .optional();
        if (locked.isEmpty() || !"PROCESSING".equals(locked.get().status()) || !claim.token().equals(locked.get().token())) return false;

        writeScos(id, m.nodes());
        jdbc.sql("""
                UPDATE scorm_package SET status = 'READY', failure_reason = NULL, version = :version, title = :title, unzipped_bytes = :bytes,
                       file_count = :files, ready_at = :now, claimed_at = NULL, claim_token = NULL
                 WHERE id = :id""")
                .param("version", m.version().code()).param("title", m.title()).param("bytes", unzippedBytes).param("files", fileCount)
                .param("now", ts(now)).param("id", id).update();
        boolean replacement = !locked.get().current() && locked.get().supersededAt() == null;
        if (replacement) {
            jdbc.sql("UPDATE scorm_package SET is_current = false, superseded_at = :now WHERE item_id = :item AND is_current AND id <> :id")
                    .param("now", ts(now)).param("item", item.get()).param("id", id).update();
            jdbc.sql("UPDATE scorm_package SET is_current = true WHERE id = :id").param("id", id).update();
        }
        return true;
    }

    /** Falló con ese motivo; no deja bytes descomprimidos en la cuota. Solo si sigue {@code PROCESSING} y la ficha es la vigente. */
    public boolean markFailed(Claim claim, PackageFailure.Reason r) {
        return jdbc.sql("""
                UPDATE scorm_package SET status = 'FAILED', failure_reason = :reason, unzipped_bytes = 0, file_count = 0, claimed_at = NULL,
                       claim_token = NULL
                 WHERE id = :id AND status = 'PROCESSING' AND claim_token = :token""")
                .param("reason", r.code()).param("id", claim.packageId()).param("token", claim.token()).update() > 0;
    }

    /**
     * El {@code .zip} no está en el almacén (restaurado sin archivos): «Paquete no disponible: vuelve a subirlo». Solo si sigue
     * {@code PROCESSING} y la ficha es la vigente.
     */
    public boolean markUnavailable(Claim claim) {
        return jdbc.sql("""
                UPDATE scorm_package SET status = 'UNAVAILABLE', failure_reason = NULL, unzipped_bytes = 0, file_count = 0, claimed_at = NULL,
                       claim_token = NULL
                 WHERE id = :id AND status = 'PROCESSING' AND claim_token = :token""")
                .param("id", claim.packageId()).param("token", claim.token()).update() > 0;
    }

    // ------------------------------------------------------------------ lecturas

    @Transactional(readOnly = true)
    public Optional<PackageRow> current(UUID itemId) {
        return jdbc.sql(PACKAGE + " WHERE item_id = :item AND is_current").param("item", itemId).query(PackageStore::packageRow).optional();
    }

    /** El reemplazo pendiente (en proceso, fallido o no disponible), si lo hay. */
    @Transactional(readOnly = true)
    public Optional<PackageRow> pendingReplacement(UUID itemId) {
        return jdbc.sql(PACKAGE + " WHERE item_id = :item AND NOT is_current AND superseded_at IS NULL ORDER BY created_at DESC, id LIMIT 1")
                .param("item", itemId).query(PackageStore::packageRow).optional();
    }

    @Transactional(readOnly = true)
    public Optional<PackageRow> find(UUID id) {
        return jdbc.sql(PACKAGE + " WHERE id = :id").param("id", id).query(PackageStore::packageRow).optional();
    }

    /** Los módulos del paquete en preorden (cada padre antes que sus hijos). */
    @Transactional(readOnly = true)
    public List<ScoRow> scos(UUID packageId) {
        return jdbc.sql(SCO + " WHERE package_id = :pkg ORDER BY position, id").param("pkg", packageId).query(PackageStore::scoRow).list();
    }

    /** Un módulo por su id (de cualquier paquete de la institución: quien llama compara el paquete y el tipo). */
    @Transactional(readOnly = true)
    public Optional<ScoRow> sco(UUID id) {
        return jdbc.sql(SCO + " WHERE id = :id").param("id", id).query(PackageStore::scoRow).optional();
    }

    /**
     * Paquetes que el barrido puede borrar: no vigentes, sin intentos y reemplazados antes de {@code olderThan} (o, si fallaron sin
     * llegar a reemplazarse, creados antes de {@code olderThan}).
     */
    @Transactional(readOnly = true)
    public List<PackageRow> sweepable(Instant olderThan) {
        return jdbc.sql(PACKAGE + " p " + """
                WHERE NOT p.is_current
                  AND NOT EXISTS (SELECT 1 FROM scorm_attempt a WHERE a.package_id = p.id)
                  AND ((p.superseded_at IS NOT NULL AND p.superseded_at < :olderThan)
                       OR (p.superseded_at IS NULL AND p.status = 'FAILED' AND p.created_at < :olderThan))
                ORDER BY p.created_at, p.id""").param("olderThan", ts(olderThan)).query(PackageStore::packageRow).list();
    }

    /** Borra el paquete (y por la cascada sus módulos) solo si sigue sin ser vigente y sin intentos. */
    public boolean delete(UUID id) {
        return jdbc.sql("""
                DELETE FROM scorm_package p WHERE p.id = :id AND NOT p.is_current
                   AND NOT EXISTS (SELECT 1 FROM scorm_attempt a WHERE a.package_id = p.id)""").param("id", id).update() > 0;
    }

    /**
     * Tras restaurar: cada paquete {@code READY}, {@code PROCESSING} o {@code UNAVAILABLE} con {@code .zip} vuelve a {@code PROCESSING},
     * sin concesión y sin bytes descomprimidos (no cuentan dos veces en la cuota mientras se reprocesa). No cambia {@code is_current} ni
     * {@code superseded_at}: un paquete reemplazado sigue reemplazado.
     */
    public int requeueAll() {
        return jdbc.sql("""
                UPDATE scorm_package SET status = 'PROCESSING', failure_reason = NULL, unzipped_bytes = 0, file_count = 0, claimed_at = NULL,
                       claim_token = NULL, claim_count = 0, ready_at = NULL
                 WHERE asset_id IS NOT NULL AND status IN ('READY', 'PROCESSING', 'UNAVAILABLE')""").update();
    }

    /** Σ {@code unzipped_bytes} de los paquetes {@code READY} y {@code PROCESSING} de la institución (cuota de archivos). */
    @Transactional(readOnly = true)
    public long unzippedBytesInUse() {
        Long sum = jdbc.sql("SELECT coalesce(sum(unzipped_bytes), 0) FROM scorm_package WHERE status IN ('READY', 'PROCESSING')")
                .query(Long.class).single();
        return sum == null ? 0 : sum;
    }

    /** Los paquetes del ítem con su {@code .zip} (para borrarlo con el ítem). */
    @Transactional(readOnly = true)
    public List<PackageRow> ofItem(UUID itemId) {
        return jdbc.sql(PACKAGE + " WHERE item_id = :item ORDER BY created_at, id").param("item", itemId).query(PackageStore::packageRow).list();
    }

    // ------------------------------------------------------------------ módulos

    /**
     * Inserta o actualiza los módulos por {@code (package_id, identifier)} en preorden (el padre ya existe cuando llega el hijo), conservando
     * el id de los que ya estaban. Los que el manifiesto ya no trae se desenganchan de su padre y se borran si ningún seguimiento los
     * referencia; los referenciados quedan sueltos (sin padre) para no romper ese seguimiento.
     */
    private void writeScos(UUID packageId, List<ManifestNode> nodes) {
        Map<String, UUID> ids = new HashMap<>();
        jdbc.sql("SELECT identifier, id FROM scorm_sco WHERE package_id = :pkg").param("pkg", packageId)
                .query(rs -> { ids.put(rs.getString(1), rs.getObject(2, UUID.class)); });
        Set<String> present = new LinkedHashSet<>();
        UUID tenant = TenantContext.require();
        List<Object[]> rows = new ArrayList<>(nodes.size());
        for (ManifestNode node : nodes) {
            UUID id = ids.computeIfAbsent(node.identifier(), k -> UUID.randomUUID());
            UUID parent = node.parentIdentifier() == null ? null : ids.get(node.parentIdentifier());
            present.add(node.identifier());
            rows.add(new Object[]{id, tenant, packageId, node.identifier(), parent, node.position(), node.title(), node.kind().name(), node.href(),
                    node.parameters(), node.masteryScore(), node.completionThreshold(), node.scaledPassingScore(), node.launchData()});
        }
        template.batchUpdate("""
                INSERT INTO scorm_sco(id, tenant_id, package_id, identifier, parent_id, position, title, kind, href, parameters, mastery_score,
                                      completion_threshold, scaled_passing_score, launch_data)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (package_id, identifier) DO UPDATE SET parent_id = EXCLUDED.parent_id, position = EXCLUDED.position,
                       title = EXCLUDED.title, kind = EXCLUDED.kind, href = EXCLUDED.href, parameters = EXCLUDED.parameters,
                       mastery_score = EXCLUDED.mastery_score, completion_threshold = EXCLUDED.completion_threshold,
                       scaled_passing_score = EXCLUDED.scaled_passing_score, launch_data = EXCLUDED.launch_data""", rows);
        List<UUID> stale = ids.entrySet().stream().filter(e -> !present.contains(e.getKey())).map(Map.Entry::getValue).toList();
        if (stale.isEmpty()) return;
        jdbc.sql("UPDATE scorm_sco SET parent_id = NULL WHERE id IN (:stale)").param("stale", stale).update();
        jdbc.sql("DELETE FROM scorm_sco s WHERE s.id IN (:stale) AND NOT EXISTS (SELECT 1 FROM scorm_track t WHERE t.sco_id = s.id)")
                .param("stale", stale).update();
    }

    // ------------------------------------------------------------------ auxiliares

    /** Bloquea la actividad: serializa altas, reemplazos y paquetes listos de un mismo ítem (siempre actividad → paquetes). */
    private void lockActivity(UUID itemId) {
        jdbc.sql("SELECT item_id FROM scorm_activity WHERE item_id = :item FOR UPDATE").param("item", itemId).query(UUID.class).optional()
                .orElseThrow(() -> new IllegalArgumentException("no SCORM activity " + itemId));
    }

    private static PackageRow packageRow(ResultSet rs, int n) throws SQLException {
        String version = rs.getString("version");
        return new PackageRow(rs.getObject("id", UUID.class), rs.getObject("item_id", UUID.class), rs.getObject("asset_id", UUID.class),
                version == null ? null : "1.2".equals(version) ? ScormVersion.V12 : ScormVersion.V2004, rs.getString("status"),
                rs.getString("failure_reason"), rs.getBoolean("is_current"), rs.getString("title"), rs.getLong("unzipped_bytes"),
                rs.getInt("file_count"), instant(rs, "created_at"), instant(rs, "ready_at"), instant(rs, "superseded_at"));
    }

    private static ScoRow scoRow(ResultSet rs, int n) throws SQLException {
        return new ScoRow(rs.getObject("id", UUID.class), rs.getObject("package_id", UUID.class), rs.getString("identifier"),
                rs.getObject("parent_id", UUID.class), rs.getInt("position"), rs.getString("title"), ScoKind.valueOf(rs.getString("kind")),
                rs.getString("href"), rs.getString("parameters"), rs.getBigDecimal("mastery_score"), rs.getBigDecimal("completion_threshold"),
                rs.getBigDecimal("scaled_passing_score"), rs.getString("launch_data"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    private static Instant instant(ResultSet rs, int column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    private static OffsetDateTime ts(Instant i) {
        return i.atOffset(ZoneOffset.UTC);
    }
}
