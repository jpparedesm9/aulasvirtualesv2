package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Grabaciones de reuniones ({@code event_recording}). La RLS acota al tenant actual. Estados: {@code RECORDING < UPLOADING < IMPORTING <
 * READY}, más {@code FAILED}. {@link #advance} solo sube en ese orden; {@link #fail} solo si no está {@code READY}.
 */
@Component
public class RecordingStore {
    public static final String RECORDING = "RECORDING", UPLOADING = "UPLOADING", IMPORTING = "IMPORTING", READY = "READY", FAILED = "FAILED";
    private static final int MAX_ERROR = 64;
    private static final String ORDER = "ARRAY['RECORDING','UPLOADING','IMPORTING','READY']";

    public record Row(UUID id, UUID eventId, UUID rtkRecordingId, UUID rtkMeetingId, UUID rtkSessionId, String status, String error, UUID assetId,
                      String inboxKey, Long sizeBytes, Integer durationSeconds, Instant startedAt, Instant stoppedAt, UUID publishedItemId,
                      Instant createdAt, Instant updatedAt) { }

    private static final String COLUMNS = """
            id, event_id, rtk_recording_id, rtk_meeting_id, rtk_session_id, status, error, asset_id, inbox_key, size_bytes, duration_seconds,
            started_at, stopped_at, published_item_id, created_at, updated_at""";

    private final JdbcClient jdbc;

    public RecordingStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    @Transactional(readOnly = true)
    public Optional<Row> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM event_recording WHERE id = :id").param("id", id).query(RecordingStore::map).optional();
    }

    @Transactional(readOnly = true)
    public Optional<Row> findByRtkId(UUID rtkRecordingId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM event_recording WHERE rtk_recording_id = :r").param("r", rtkRecordingId)
                .query(RecordingStore::map).optional();
    }

    /** Las grabaciones de un evento, de la más antigua a la más reciente. */
    @Transactional(readOnly = true)
    public List<Row> byEvent(UUID eventId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM event_recording WHERE event_id = :e ORDER BY created_at, id").param("e", eventId)
                .query(RecordingStore::map).list();
    }

    /**
     * El evento al que pertenece una reunión de RealtimeKit: el que la tiene vigente o, si ya no la tiene, el de una grabación anterior de
     * esa reunión (el evento se movió y la reunión se descartó).
     */
    @Transactional(readOnly = true)
    public Optional<UUID> eventOfMeeting(UUID meetingId) {
        Optional<UUID> current = jdbc.sql("SELECT id FROM event WHERE meeting_id = :m").param("m", meetingId).query(UUID.class).optional();
        if (current.isPresent()) return current;
        return jdbc.sql("SELECT event_id FROM event_recording WHERE rtk_meeting_id = :m ORDER BY created_at LIMIT 1").param("m", meetingId)
                .query(UUID.class).optional();
    }

    /**
     * Inserta la fila (tenant actual) y devuelve su id. Si ya existe una con ese {@code rtk_recording_id} (entrega concurrente) devuelve
     * el id de la existente; {@code null} si ese id de RealtimeKit pertenece a otra institución.
     */
    @Transactional
    public UUID insert(Row r) {
        UUID id = r.id() != null ? r.id() : UUID.randomUUID();
        int n = jdbc.sql("""
                INSERT INTO event_recording (id, tenant_id, event_id, rtk_recording_id, rtk_meeting_id, rtk_session_id, status, error, asset_id,
                                             inbox_key, size_bytes, duration_seconds, started_at, stopped_at)
                VALUES (:id, :tenant, :event, :rtk, :meeting, :session, :status, :error, :asset, :inbox, :size, :duration, :started, :stopped)
                ON CONFLICT (rtk_recording_id) DO NOTHING""")
                .param("id", id).param("tenant", TenantContext.require()).param("event", r.eventId()).param("rtk", r.rtkRecordingId())
                .param("meeting", r.rtkMeetingId()).param("session", r.rtkSessionId()).param("status", r.status()).param("error", shorten(r.error()))
                .param("asset", r.assetId()).param("inbox", r.inboxKey()).param("size", r.sizeBytes()).param("duration", r.durationSeconds())
                .param("started", odt(r.startedAt())).param("stopped", odt(r.stoppedAt())).update();
        if (n == 1) return id;
        return findByRtkId(r.rtkRecordingId()).map(Row::id).orElse(null);
    }

    /**
     * Pasa a {@code to} solo si ese estado está estrictamente más adelante en el orden (un {@code FAILED} no avanza). De {@code patch} se
     * aplican, cuando no son nulos: sesión, clave de bandeja, tamaño, duración, inicio y fin. {@code false} si no había nada que avanzar.
     */
    @Transactional
    public boolean advance(UUID id, String to, Row patch) {
        return jdbc.sql("UPDATE event_recording SET status = :to, rtk_session_id = COALESCE(:session, rtk_session_id),"
                + " inbox_key = COALESCE(:inbox, inbox_key), size_bytes = COALESCE(:size, size_bytes),"
                + " duration_seconds = COALESCE(:duration, duration_seconds), started_at = COALESCE(:started, started_at),"
                + " stopped_at = COALESCE(:stopped, stopped_at), updated_at = now()"
                + " WHERE id = :id AND array_position(" + ORDER + ", status) < array_position(" + ORDER + ", CAST(:to AS text))")
                .param("id", id).param("to", to).param("session", patch.rtkSessionId()).param("inbox", patch.inboxKey()).param("size", patch.sizeBytes())
                .param("duration", patch.durationSeconds()).param("started", odt(patch.startedAt())).param("stopped", odt(patch.stoppedAt())).update() == 1;
    }

    /** {@code FAILED} con un motivo corto; nunca sobre una grabación ya {@code READY}. */
    @Transactional
    public boolean fail(UUID id, String error) {
        return jdbc.sql("UPDATE event_recording SET status = 'FAILED', error = :error, updated_at = now() WHERE id = :id AND status <> 'READY'")
                .param("id", id).param("error", shorten(error)).update() == 1;
    }

    /** {@code READY} con su asset, solo desde {@code IMPORTING} o {@code FAILED} (recuperación); {@code false} en cualquier otro caso. */
    @Transactional
    public boolean ready(UUID id, UUID assetId) {
        return jdbc.sql("UPDATE event_recording SET status = 'READY', asset_id = :asset, error = NULL, updated_at = now() WHERE id = :id AND status IN ('IMPORTING', 'FAILED')")
                .param("id", id).param("asset", assetId).update() == 1;
    }

    /** Filas en alguno de esos estados sin tocar desde antes de {@code before}, las más antiguas primero. */
    @Transactional(readOnly = true)
    public List<Row> stale(Set<String> statuses, Instant before, int limit) {
        if (statuses.isEmpty()) return List.of();
        return jdbc.sql("SELECT " + COLUMNS + " FROM event_recording WHERE status IN (:statuses) AND updated_at < :before ORDER BY updated_at, id LIMIT :limit")
                .param("statuses", List.copyOf(statuses)).param("before", odt(before)).param("limit", limit).query(RecordingStore::map).list();
    }

    /** Bloquea la fila hasta el fin de la transacción si sigue {@code IMPORTING}; {@code SKIP LOCKED}: vacío al instante si otra la tiene. */
    @Transactional
    public Optional<Row> lockImporting(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM event_recording WHERE id = :id AND status = 'IMPORTING' FOR UPDATE SKIP LOCKED")
                .param("id", id).query(RecordingStore::map).optional();
    }

    /**
     * Arrienda la fila {@code IMPORTING} a quien importa: la deja «tocada» en el FUTURO ({@code updated_at = now() + lease}). Solo se puede
     * arrendar una fila con {@code updated_at <= now()}, así que una acabada de crear por el webhook o liberada tras un intento fallido está
     * libre y una arrendada no. Es la hora de la base de datos en las dos comparaciones (un solo reloj). Quien llama la bloquea antes con
     * {@link #lockImporting}.
     */
    @Transactional
    public boolean lease(UUID id, Duration lease) {
        return jdbc.sql("UPDATE event_recording SET updated_at = now() + :secs * interval '1 second' WHERE id = :id AND status = 'IMPORTING' AND updated_at <= now()")
                .param("id", id).param("secs", lease.toSeconds()).update() == 1;
    }

    /**
     * Guarda el asset ya importado SIN cambiar el estado: si el proceso cae antes de pasar a {@code READY}, el reintento lo encuentra y no
     * importa otra vez. No toca {@code updated_at} (el arrendamiento sigue). Solo en {@code IMPORTING} o {@code FAILED}.
     */
    @Transactional
    public boolean attachAsset(UUID id, UUID assetId) {
        return jdbc.sql("UPDATE event_recording SET asset_id = :asset WHERE id = :id AND status IN ('IMPORTING', 'FAILED')")
                .param("id", id).param("asset", assetId).update() == 1;
    }

    /** Intento fallido de importación que aún admite otro: guarda el motivo y libera el arrendamiento ({@code updated_at = now()}). */
    @Transactional
    public boolean recordAttempt(UUID id, String error) {
        return jdbc.sql("UPDATE event_recording SET error = :error, updated_at = now() WHERE id = :id AND status = 'IMPORTING'")
                .param("id", id).param("error", shorten(error)).update() == 1;
    }

    /**
     * Marca como revisada ahora una fila {@code RECORDING}/{@code UPLOADING} (el sondeo rota así las que no cambian, en vez de repetir siempre
     * las mismas). Con ese guardia nunca toca una fila que mientras tanto pasó a {@code IMPORTING} y fue arrendada: soltaría el arrendamiento.
     */
    @Transactional
    public boolean touch(UUID id) {
        return jdbc.sql("UPDATE event_recording SET updated_at = now() WHERE id = :id AND status IN ('RECORDING', 'UPLOADING')").param("id", id).update() == 1;
    }

    /**
     * Filas {@code IMPORTING} que nadie tiene y llevan quietas más de {@code idle}: las más antiguas primero. Las arrendadas
     * ({@code updated_at} en el futuro) no salen, y las recién creadas o falladas esperan a que su oyente o su reintento tenga ocasión.
     */
    @Transactional(readOnly = true)
    public List<Row> importable(Duration idle, int limit) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM event_recording WHERE status = 'IMPORTING' AND updated_at < now() - :secs * interval '1 second' ORDER BY updated_at, id LIMIT :limit")
                .param("secs", idle.toSeconds()).param("limit", limit).query(RecordingStore::map).list();
    }

    /**
     * Anota el ítem del curso en que se publicó la grabación; solo una {@code READY} y todavía sin publicar: es lo que decide, en la API, quién
     * publicó (la que recibe {@code false} no gana). Cualquier otra no tiene vídeo que publicar.
     */
    @Transactional
    public boolean setPublished(UUID id, UUID itemId) {
        return jdbc.sql("UPDATE event_recording SET published_item_id = :item, updated_at = now() WHERE id = :id AND published_item_id IS NULL AND status = 'READY'")
                .param("id", id).param("item", itemId).update() == 1;
    }

    /**
     * Assets de las grabaciones de esos eventos que no se han publicado (los publicados son ya el vídeo de un curso). Se leen antes de borrar
     * el evento: sus filas caen con él.
     */
    @Transactional(readOnly = true)
    public List<UUID> unpublishedAssetIds(Collection<UUID> eventIds) {
        if (eventIds.isEmpty()) return List.of();
        return jdbc.sql("SELECT asset_id FROM event_recording WHERE event_id IN (:events) AND asset_id IS NOT NULL AND published_item_id IS NULL ORDER BY created_at, id")
                .param("events", List.copyOf(eventIds)).query(UUID.class).list();
    }

    @Transactional
    public boolean delete(UUID id) {
        return jdbc.sql("DELETE FROM event_recording WHERE id = :id").param("id", id).update() == 1;
    }

    private static String shorten(String s) { return s == null || s.length() <= MAX_ERROR ? s : s.substring(0, MAX_ERROR); }

    private static OffsetDateTime odt(Instant i) { return i == null ? null : i.atOffset(ZoneOffset.UTC); }

    private static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime v = rs.getObject(col, OffsetDateTime.class);
        return v == null ? null : v.toInstant();
    }

    private static Row map(ResultSet rs, int i) throws SQLException {
        int duration = rs.getInt("duration_seconds");
        Integer durationOrNull = rs.wasNull() ? null : duration;
        long size = rs.getLong("size_bytes");
        Long sizeOrNull = rs.wasNull() ? null : size;
        return new Row(rs.getObject("id", UUID.class), rs.getObject("event_id", UUID.class), rs.getObject("rtk_recording_id", UUID.class),
                rs.getObject("rtk_meeting_id", UUID.class), rs.getObject("rtk_session_id", UUID.class), rs.getString("status"), rs.getString("error"),
                rs.getObject("asset_id", UUID.class), rs.getString("inbox_key"), sizeOrNull, durationOrNull, instant(rs, "started_at"),
                instant(rs, "stopped_at"), rs.getObject("published_item_id", UUID.class), instant(rs, "created_at"), instant(rs, "updated_at"));
    }

    /** Anota los segundos ya contados en el cupo de grabación (una sola vez por grabación): {@code true} si este llamador los anotó. */
    @Transactional
    public boolean markBilled(UUID id, int seconds) {
        return jdbc.sql("UPDATE event_recording SET billed_seconds = :s, updated_at = now() WHERE id = :id AND billed_seconds IS NULL")
                .param("id", id).param("s", seconds).update() == 1;
    }
}
