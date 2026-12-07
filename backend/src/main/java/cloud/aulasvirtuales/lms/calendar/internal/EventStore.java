package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Filas de `event`. La RLS acota al tenant actual; `between` recibe los cursos visibles para el usuario (lo decide el servicio). */
@Component
public class EventStore {
    static final Duration MEETING_OPENS_BEFORE = Duration.ofMinutes(15), MEETING_CLOSES_AFTER = Duration.ofHours(2);

    public record Row(UUID id, UUID courseId, String title, String description, Instant startsAt, int durationMinutes, String timezone,
                      String locationKind, String locationUrl, String locationAddress, UUID coverAssetId, UUID createdBy,
                      Instant createdAt, Instant updatedAt, int sequence, Instant reminderSentAt,
                      UUID seriesId, LocalDate seriesDate, boolean detached, UUID cohortId, UUID groupId, UUID sectionId,
                      String meetingProvider, UUID meetingId, Instant meetingLiveSince) {
        /** Sin paralelo (la forma anterior a los paralelos): lo que no dirige el evento a uno. */
        public Row(UUID id, UUID courseId, String title, String description, Instant startsAt, int durationMinutes, String timezone,
                   String locationKind, String locationUrl, String locationAddress, UUID coverAssetId, UUID createdBy,
                   Instant createdAt, Instant updatedAt, int sequence, Instant reminderSentAt,
                   UUID seriesId, LocalDate seriesDate, boolean detached, UUID cohortId, UUID sectionId,
                   String meetingProvider, UUID meetingId, Instant meetingLiveSince) {
            this(id, courseId, title, description, startsAt, durationMinutes, timezone, locationKind, locationUrl, locationAddress, coverAssetId,
                    createdBy, createdAt, updatedAt, sequence, reminderSentAt, seriesId, seriesDate, detached, cohortId, null, sectionId,
                    meetingProvider, meetingId, meetingLiveSince);
        }
        public Instant endsAt() { return startsAt.plus(Duration.ofMinutes(durationMinutes)); }
        /** Desde cuándo se puede entrar a la reunión de la plataforma: 15 min antes del inicio. */
        public Instant meetingOpensAt() { return startsAt.minus(MEETING_OPENS_BEFORE); }
        /** Hasta cuándo se puede entrar: 2 h después del fin previsto. */
        public Instant meetingClosesAt() { return endsAt().plus(MEETING_CLOSES_AFTER); }
        public Row withTitle(String v) { return new Row(id, courseId, v, description, startsAt, durationMinutes, timezone, locationKind, locationUrl, locationAddress, coverAssetId, createdBy, createdAt, updatedAt, sequence, reminderSentAt, seriesId, seriesDate, detached, cohortId, groupId, sectionId, meetingProvider, meetingId, meetingLiveSince); }
        public Row withStartsAt(Instant v) { return new Row(id, courseId, title, description, v, durationMinutes, timezone, locationKind, locationUrl, locationAddress, coverAssetId, createdBy, createdAt, updatedAt, sequence, reminderSentAt, seriesId, seriesDate, detached, cohortId, groupId, sectionId, meetingProvider, meetingId, meetingLiveSince); }
        public Row withSequence(int v) { return new Row(id, courseId, title, description, startsAt, durationMinutes, timezone, locationKind, locationUrl, locationAddress, coverAssetId, createdBy, createdAt, updatedAt, v, reminderSentAt, seriesId, seriesDate, detached, cohortId, groupId, sectionId, meetingProvider, meetingId, meetingLiveSince); }
        public Row withSeries(UUID sid, LocalDate date, boolean det) { return new Row(id, courseId, title, description, startsAt, durationMinutes, timezone, locationKind, locationUrl, locationAddress, coverAssetId, createdBy, createdAt, updatedAt, sequence, reminderSentAt, sid, date, det, cohortId, groupId, sectionId, meetingProvider, meetingId, meetingLiveSince); }
        /** La audiencia limitada: a lo sumo una de las dos (lo valida quien la fija). */
        public Row withAudience(UUID cohort, UUID group) { return new Row(id, courseId, title, description, startsAt, durationMinutes, timezone, locationKind, locationUrl, locationAddress, coverAssetId, createdBy, createdAt, updatedAt, sequence, reminderSentAt, seriesId, seriesDate, detached, cohort, group, sectionId, meetingProvider, meetingId, meetingLiveSince); }
        public Row withSection(UUID v) { return new Row(id, courseId, title, description, startsAt, durationMinutes, timezone, locationKind, locationUrl, locationAddress, coverAssetId, createdBy, createdAt, updatedAt, sequence, reminderSentAt, seriesId, seriesDate, detached, cohortId, groupId, v, meetingProvider, meetingId, meetingLiveSince); }
        public Row withSchedule(Instant v, int seq) { return new Row(id, courseId, title, description, v, durationMinutes, timezone, locationKind, locationUrl, locationAddress, coverAssetId, createdBy, createdAt, updatedAt, seq, reminderSentAt, seriesId, seriesDate, detached, cohortId, groupId, sectionId, meetingProvider, meetingId, meetingLiveSince); }
    }

    private static final String SELECT = """
            SELECT id, course_id, title, description, starts_at, duration_minutes, timezone, location_kind, location_url,
                   location_address, cover_asset_id, created_by, created_at, updated_at, sequence, reminder_sent_at,
                   series_id, series_date, detached, cohort_id, group_id, section_id, meeting_provider, meeting_id, meeting_live_since
              FROM event""";

    private final JdbcClient jdbc;
    public EventStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /** Escribe la fila con {@code r.id()} (el servicio lo genera para componer la URL de la reunión); si viene nulo, uno nuevo. */
    @Transactional
    public UUID insert(Row r) {
        UUID id = r.id() != null ? r.id() : UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO event (id, tenant_id, course_id, title, description, starts_at, duration_minutes, timezone, location_kind,
                                   location_url, location_address, cover_asset_id, created_by, series_id, series_date, detached, cohort_id,
                                   group_id, section_id, meeting_provider)
                VALUES (:id, :tenant, :course, :title, :description, :starts, :duration, :tz, :kind, :url, :address, :cover, :by,
                        :series, :sdate, :detached, :cohort, :group, :section, :provider)""")
                .param("id", id).param("tenant", TenantContext.require()).param("course", r.courseId()).param("title", r.title())
                .param("description", r.description()).param("starts", odt(r.startsAt())).param("duration", r.durationMinutes())
                .param("tz", r.timezone()).param("kind", r.locationKind()).param("url", r.locationUrl())
                .param("address", r.locationAddress()).param("cover", r.coverAssetId()).param("by", r.createdBy())
                .param("series", r.seriesId()).param("sdate", r.seriesDate()).param("detached", r.detached())
                .param("cohort", r.cohortId()).param("group", r.groupId()).param("section", r.sectionId())
                .param("provider", r.meetingProvider()).update();
        return id;
    }

    @Transactional(readOnly = true)
    public Optional<Row> find(UUID id) {
        return jdbc.sql(SELECT + " WHERE id = :id").param("id", id).query(EventStore::map).optional();
    }

    @Transactional
    public boolean update(Row r) {
        return jdbc.sql("""
                UPDATE event SET title = :title, description = :description, starts_at = :starts, duration_minutes = :duration,
                       timezone = :tz, location_kind = :kind, location_url = :url, location_address = :address,
                       cover_asset_id = :cover, sequence = :sequence, detached = :detached, series_date = :sdate,
                       cohort_id = :cohort, group_id = :group, section_id = :section, meeting_provider = :provider, updated_at = now()
                 WHERE id = :id""")
                .param("id", r.id()).param("title", r.title()).param("description", r.description()).param("starts", odt(r.startsAt()))
                .param("duration", r.durationMinutes()).param("tz", r.timezone()).param("kind", r.locationKind()).param("url", r.locationUrl())
                .param("address", r.locationAddress()).param("cover", r.coverAssetId()).param("sequence", r.sequence())
                .param("detached", r.detached()).param("sdate", r.seriesDate()).param("cohort", r.cohortId())
                .param("group", r.groupId()).param("section", r.sectionId()).param("provider", r.meetingProvider()).update() == 1;
    }

    /** Guarda la reunión creada en RealtimeKit; solo si el evento aún no tiene una (otra entrada concurrente ganó si devuelve false). */
    @Transactional
    public boolean setMeeting(UUID id, UUID meetingId) {
        return jdbc.sql("UPDATE event SET meeting_id = :m WHERE id = :id AND meeting_id IS NULL").param("id", id).param("m", meetingId).update() == 1;
    }

    /**
     * Function: clearMeeting
     *
     * Forgets the event's meeting, its "live" mark, its Nexora reference and its reconciliation stamp: the next join creates another one
     * (which the sweep reconciles in its turn).
     *
     * Parameters:
     *   id - event id.
     *
     * Returns:
     *   false if the event had no meeting.
     */
    @Transactional
    public boolean clearMeeting(UUID id) {
        return jdbc.sql("UPDATE event SET meeting_id = NULL, meeting_live_since = NULL, meeting_ref = NULL, meeting_reconciled_at = NULL"
                        + " WHERE id = :id AND meeting_id IS NOT NULL")
                .param("id", id).update() == 1;
    }

    /**
     * Function: setMeetingRef
     *
     * Stores Nexora's own meeting id ("mtg_...") on the event. Kept out of Row on purpose: only Nexora flows use it.
     *
     * Parameters:
     *   eventId - event id.
     *   ref - Nexora meeting id.
     *
     * Returns:
     *   true if the event exists and the reference was stored.
     */
    @Transactional
    public boolean setMeetingRef(UUID eventId, String ref) {
        return jdbc.sql("UPDATE event SET meeting_ref = :ref WHERE id = :id").param("id", eventId).param("ref", ref).update() == 1;
    }

    /**
     * Function: meetingRef
     *
     * Parameters:
     *   eventId - event id.
     *
     * Returns:
     *   Nexora's meeting id of the event, or empty if the event does not exist or has none.
     */
    @Transactional(readOnly = true)
    public Optional<String> meetingRef(UUID eventId) {
        return jdbc.sql("SELECT meeting_ref FROM event WHERE id = :id AND meeting_ref IS NOT NULL")
                .param("id", eventId).query(String.class).optional();
    }

    /**
     * Function: lockMeetingRef
     *
     * Locks the event row until the end of the transaction and reads its Nexora reference. A plain {@code FOR UPDATE}: if an entry is
     * creating the meeting right now (it holds the row lock), this waits for it and reads the reference it stored, so a meeting that is
     * about to be discarded or deleted is never missed.
     *
     * Parameters:
     *   eventId - event id.
     *
     * Returns:
     *   Nexora's meeting id of the event, or empty if the event does not exist or has none.
     */
    @Transactional
    public Optional<String> lockMeetingRef(UUID eventId) {
        return jdbc.sql("SELECT meeting_ref FROM event WHERE id = :id FOR UPDATE").param("id", eventId)
                .query((rs, n) -> Optional.ofNullable(rs.getString(1))).optional().flatMap(ref -> ref);
    }

    /**
     * Function: recordSession
     *
     * Records a metered Nexora session once: a repeated notice for the same session inserts nothing, so it never bills twice. The row
     * outlives the event (its {@code event_id} becomes NULL when the event is deleted).
     *
     * Parameters:
     *   tenantId - tenant that is billed for the session.
     *   sessionId - Nexora session id (primary key).
     *   eventId - event the session belongs to; null when it no longer exists (a late notice for a deleted event is still billed).
     *   minutes - metered minutes of the session.
     *
     * Returns:
     *   true only if this call inserted the row.
     */
    @Transactional
    public boolean recordSession(UUID tenantId, String sessionId, UUID eventId, int minutes) {
        return jdbc.sql("INSERT INTO event_meeting_session(tenant_id, session_id, event_id, minutes) VALUES (:t, :s, CAST(:e AS uuid), :m)"
                        + " ON CONFLICT (session_id) DO NOTHING")
                .param("t", tenantId).param("s", sessionId).param("e", eventId).param("m", minutes).update() == 1;
    }

    /**
     * {@code since} = la reunión empezó; nulo = terminó. Por id de reunión de RealtimeKit; {@code false} si ningún evento la tiene. El
     * primer inicio queda además en {@code meeting_held_at} (la sesión se celebró), que ni el fin ni un nuevo inicio cambian.
     */
    @Transactional
    public boolean setLive(UUID meetingId, Instant since) {
        return jdbc.sql("UPDATE event SET meeting_live_since = CAST(:since AS timestamptz),"
                        + " meeting_held_at = COALESCE(meeting_held_at, CAST(:since AS timestamptz)) WHERE meeting_id = :m")
                .param("m", meetingId).param("since", odt(since)).update() == 1;
    }

    /**
     * Reclama una reunión «en curso» para medirla: la deja de estar solo si sigue con el {@code live_since} leído. Devuelve si la reclamó.
     * Con dos réplicas (barrido de avisos perdidos) o un aviso de fin repetido, solo quien la reclama mide sus minutos: si no, la
     * institución pagaba dos veces los minutos de reunión (cupo del plan y paquetes comprados).
     */
    @Transactional
    public boolean claimLive(UUID eventId, Instant since) {
        return jdbc.sql("UPDATE event SET meeting_live_since = NULL WHERE id = :id AND meeting_live_since = CAST(:since AS timestamptz)")
                .param("id", eventId).param("since", odt(since)).update() == 1;
    }

    /** Reunión que termina: {@code live_since} y duración planificada, para medir minutos (ADR-0101). */
    public record LiveMeeting(UUID eventId, UUID meetingId, Instant liveSince, int durationMinutes) { }

    /**
     * Function: clearStaleLive
     *
     * Clears the "live" mark of the events whose meeting started longer ago than their duration plus 2 h (the "ended" notice never
     * arrived). A NEXORA event with a Nexora meeting is left alone: {@link #nexoraToReconcile} lists it and the sweep clears it only after
     * reconciling its sessions with Nexora.
     *
     * Parameters:
     *   now - current instant.
     *
     * Returns:
     *   how many events were cleared.
     */
    @Transactional
    public int clearStaleLive(Instant now) {
        return jdbc.sql("UPDATE event SET meeting_live_since = NULL WHERE meeting_live_since IS NOT NULL"
                + " AND NOT (meeting_provider = 'NEXORA' AND meeting_ref IS NOT NULL)"
                + " AND meeting_live_since < CAST(:now AS timestamptz) - (duration_minutes * interval '1 minute' + interval '2 hours')")
                .param("now", odt(now)).update();
    }

    /**
     * Function: staleLive
     *
     * RealtimeKit events "live" whose "ended" notice did not arrive (same age condition as {@link #clearStaleLive}), to meter them with
     * the estimate before clearing them. Only REALTIMEKIT: a NEXORA event has {@code meeting_id} = its own id and is metered from Nexora's
     * real sessions; estimating it here as well would bill it twice.
     *
     * Parameters:
     *   now - current instant.
     *
     * Returns:
     *   the stale RealtimeKit meetings.
     */
    @Transactional(readOnly = true)
    public List<LiveMeeting> staleLive(Instant now) {
        return jdbc.sql("SELECT id, meeting_id, meeting_live_since, duration_minutes FROM event WHERE meeting_live_since IS NOT NULL AND meeting_id IS NOT NULL"
                + " AND meeting_provider = 'REALTIMEKIT'"
                + " AND meeting_live_since < CAST(:now AS timestamptz) - (duration_minutes * interval '1 minute' + interval '2 hours')")
                .param("now", odt(now)).query((rs, n) -> new LiveMeeting(rs.getObject("id", UUID.class), rs.getObject("meeting_id", UUID.class),
                        instant(rs, "meeting_live_since"), rs.getInt("duration_minutes"))).list();
    }

    /** A NEXORA meeting to reconcile: the event, its Nexora meeting and the "live since" read (null if not live; cleared only if unchanged). */
    public record NexoraLive(UUID eventId, String meetingRef, Instant liveSince) { }

    /** Most NEXORA meetings reconciled per sweep and tenant (one Nexora call each). */
    static final int RECONCILE_BATCH = 50;

    /**
     * Function: nexoraToReconcile
     *
     * NEXORA meetings to reconcile with Nexora's sessions, independently of the webhooks: those whose entry window closed (start plus
     * duration plus 2 h, as {@link Row#meetingClosesAt}) and were not reconciled yet ({@code meeting_reconciled_at} NULL), and those still
     * "live" past their duration plus 2 h (same age condition as {@link #clearStaleLive}), stamped or not. Oldest first, at most
     * {@link #RECONCILE_BATCH}.
     *
     * Parameters:
     *   now - current instant.
     *
     * Returns:
     *   the meetings to reconcile in the current tenant.
     */
    @Transactional(readOnly = true)
    public List<NexoraLive> nexoraToReconcile(Instant now) {
        return jdbc.sql("SELECT id, meeting_ref, meeting_live_since FROM event WHERE meeting_provider = 'NEXORA' AND meeting_ref IS NOT NULL AND ("
                        + "(meeting_reconciled_at IS NULL"
                        + " AND starts_at + (duration_minutes * interval '1 minute' + interval '2 hours') < CAST(:now AS timestamptz))"
                        + " OR (meeting_live_since IS NOT NULL"
                        + " AND meeting_live_since < CAST(:now AS timestamptz) - (duration_minutes * interval '1 minute' + interval '2 hours')))"
                        + " ORDER BY starts_at, id LIMIT " + RECONCILE_BATCH)
                .param("now", odt(now)).query((rs, n) -> new NexoraLive(rs.getObject("id", UUID.class), rs.getString("meeting_ref"),
                        instant(rs, "meeting_live_since"))).list();
    }

    /**
     * Function: markReconciled
     *
     * Stamps the event's Nexora meeting as reconciled, only if {@code ref} is still its meeting (a meeting discarded meanwhile does not
     * stamp the new one).
     *
     * Parameters:
     *   eventId - event id.
     *   ref - Nexora meeting id that was reconciled.
     *
     * Returns:
     *   true if the stamp was stored.
     */
    @Transactional
    public boolean markReconciled(UUID eventId, String ref) {
        return jdbc.sql("UPDATE event SET meeting_reconciled_at = now() WHERE id = :id AND meeting_ref = :ref")
                .param("id", eventId).param("ref", ref).update() == 1;
    }

    /**
     * Function: startNexoraSession
     *
     * A Nexora room session started. Only for the event's current meeting ({@code meeting_ref} = {@code ref}): marks the event as held
     * (first time only) and "live" since {@code since}, unless that session was already recorded as ended (its "ended" notice arrived
     * first) or the event is already live with a later session (a late start of an earlier session).
     *
     * Parameters:
     *   eventId - event id.
     *   ref - Nexora meeting id of the notice.
     *   sessionId - Nexora session id.
     *   since - start of the session.
     *
     * Returns:
     *   true if the event's current meeting is {@code ref}.
     */
    @Transactional
    public boolean startNexoraSession(UUID eventId, String ref, String sessionId, Instant since) {
        return jdbc.sql("UPDATE event SET meeting_held_at = COALESCE(meeting_held_at, CAST(:since AS timestamptz)),"
                        + " meeting_live_since = CASE WHEN NOT EXISTS (SELECT 1 FROM event_meeting_session s WHERE s.session_id = :s)"
                        + " AND (meeting_live_since IS NULL OR meeting_live_since <= CAST(:since AS timestamptz))"
                        + " THEN CAST(:since AS timestamptz) ELSE meeting_live_since END"
                        + " WHERE id = :id AND meeting_ref = :ref")
                .param("id", eventId).param("ref", ref).param("s", sessionId).param("since", odt(since)).update() == 1;
    }

    /**
     * Function: endNexoraSession
     *
     * A Nexora room session ended: the event stops being "live" only if {@code ref} is still its current meeting and the live mark is
     * not from a later session ({@code endedAt} null skips that check).
     *
     * Parameters:
     *   eventId - event id.
     *   ref - Nexora meeting id of the notice.
     *   endedAt - end of the session, or null.
     *
     * Returns:
     *   true if the live mark was cleared.
     */
    @Transactional
    public boolean endNexoraSession(UUID eventId, String ref, Instant endedAt) {
        return jdbc.sql("UPDATE event SET meeting_live_since = NULL WHERE id = :id AND meeting_ref = :ref AND meeting_live_since IS NOT NULL"
                        + " AND (CAST(:ended AS timestamptz) IS NULL OR meeting_live_since <= CAST(:ended AS timestamptz))")
                .param("id", eventId).param("ref", ref).param("ended", odt(endedAt)).update() == 1;
    }

    /**
     * Function: markHeld
     *
     * Records that the event's meeting was held (first time only), for live attendance. Used when a session is known only from its end.
     *
     * Parameters:
     *   eventId - event id.
     *   at - when the session started.
     */
    @Transactional
    public void markHeld(UUID eventId, Instant at) {
        jdbc.sql("UPDATE event SET meeting_held_at = COALESCE(meeting_held_at, CAST(:at AS timestamptz)) WHERE id = :id")
                .param("id", eventId).param("at", odt(at)).update();
    }

    /** La reunión en curso de ese id de RealtimeKit (vacío si no está en curso). */
    @Transactional(readOnly = true)
    public Optional<LiveMeeting> liveByMeeting(UUID meetingId) {
        return jdbc.sql("SELECT id, meeting_id, meeting_live_since, duration_minutes FROM event WHERE meeting_id = :m AND meeting_live_since IS NOT NULL").param("m", meetingId)
                .query((rs, n) -> new LiveMeeting(rs.getObject("id", UUID.class), rs.getObject("meeting_id", UUID.class), instant(rs, "meeting_live_since"),
                        rs.getInt("duration_minutes"))).optional();
    }

    /**
     * Registra la primera entrada de una persona a una reunión (idempotente); bajo la institución del contexto (RLS). Queda ligada al
     * evento: la reunión puede olvidarse ({@link #clearMeeting}) y la asistencia sigue contando.
     */
    @Transactional
    public void recordJoin(UUID tenantId, UUID eventId, UUID meetingId, UUID userId) {
        jdbc.sql("INSERT INTO event_meeting_join (tenant_id, event_id, meeting_id, user_id) VALUES (:t, :e, :m, :u)"
                        + " ON CONFLICT (meeting_id, user_id) DO NOTHING")
                .param("t", tenantId).param("e", eventId).param("m", meetingId).param("u", userId).update();
    }

    /** Eventos del curso cuya reunión llegó a iniciarse alguna vez ({@code meeting_held_at}), aunque ya terminara u olvidara la reunión. */
    @Transactional(readOnly = true)
    public List<Row> heldOfCourse(UUID courseId) {
        return jdbc.sql(SELECT + " WHERE course_id = :c AND meeting_held_at IS NOT NULL ORDER BY starts_at, id").param("c", courseId)
                .query(EventStore::map).list();
    }

    @Transactional(readOnly = true)
    public int countJoins(UUID meetingId) {
        return jdbc.sql("SELECT count(*) FROM event_meeting_join WHERE meeting_id = :m").param("m", meetingId).query(Integer.class).single();
    }

    /**
     * Intenta bloquear la fila hasta el fin de la transacción: serializa la creación perezosa de la reunión. {@code SKIP LOCKED}: si otra
     * transacción ya la tiene bloqueada (o el evento ya no existe) devuelve vacío al instante, sin esperar dentro de la base de datos.
     */
    @Transactional
    public Optional<Row> tryLockForMeeting(UUID id) {
        return jdbc.sql(SELECT + " WHERE id = :id FOR UPDATE SKIP LOCKED").param("id", id).query(EventStore::map).optional();
    }

    /** Une un evento suelto a una serie; 0 filas si ya tenía una (otra conversión concurrente ganó) o ya no existe. */
    @Transactional
    public boolean attachToSeries(UUID id, UUID seriesId, LocalDate seriesDate) {
        return jdbc.sql("UPDATE event SET series_id = :s, series_date = :d, updated_at = now() WHERE id = :id AND series_id IS NULL")
                .param("id", id).param("s", seriesId).param("d", seriesDate).update() == 1;
    }

    @Transactional
    public boolean delete(UUID id) { return jdbc.sql("DELETE FROM event WHERE id = :id").param("id", id).update() == 1; }

    /**
     * Eventos que solapan [from, to): los de los cursos dados y, si se pide, los de institución (course_id nulo). La cota
     * {@code starts_at > from − 1440 min} (la duración máxima) acota el índice por abajo; la del final exacto no es sargable.
     */
    @Transactional(readOnly = true)
    public List<Row> between(Instant from, Instant to, Collection<UUID> courseIds, boolean includeInstitution) {
        String courseClause = courseIds.isEmpty() ? "FALSE" : "course_id IN (:courses)";
        var q = jdbc.sql(SELECT + " WHERE starts_at < :to AND starts_at > :from - interval '1440 minutes'"
                        + " AND starts_at + make_interval(mins => duration_minutes) > :from"
                        + " AND ((:inst AND course_id IS NULL) OR (" + courseClause + ")) ORDER BY starts_at, id")
                .param("from", odt(from)).param("to", odt(to)).param("inst", includeInstitution);
        if (!courseIds.isEmpty()) q = q.param("courses", List.copyOf(courseIds));
        return q.query(EventStore::map).list();
    }

    @Transactional(readOnly = true)
    public List<Row> reminderCandidates(Instant now, Duration lead) {
        return jdbc.sql(SELECT + " WHERE reminder_sent_at IS NULL AND starts_at >= :now AND starts_at <= :until ORDER BY starts_at")
                .param("now", odt(now)).param("until", odt(now.plus(lead))).query(EventStore::map).list();
    }

    /** Idempotente entre instancias: solo la primera que marque recibe 1 fila. */
    @Transactional
    public boolean markReminded(UUID id, Instant at) {
        return jdbc.sql("UPDATE event SET reminder_sent_at = :at WHERE id = :id AND reminder_sent_at IS NULL")
                .param("id", id).param("at", odt(at)).update() == 1;
    }

    @Transactional
    public boolean clearReminder(UUID id) {
        return jdbc.sql("UPDATE event SET reminder_sent_at = NULL WHERE id = :id AND reminder_sent_at IS NOT NULL").param("id", id).update() == 1;
    }

    @Transactional(readOnly = true)
    public List<Row> futureOfSeries(UUID seriesId, Instant now) {
        return jdbc.sql(SELECT + " WHERE series_id = :s AND starts_at >= :now ORDER BY starts_at, id")
                .param("s", seriesId).param("now", odt(now)).query(EventStore::map).list();
    }

    @Transactional(readOnly = true)
    public List<Row> allOfSeries(UUID seriesId) {
        return jdbc.sql(SELECT + " WHERE series_id = :s ORDER BY starts_at, id").param("s", seriesId).query(EventStore::map).list();
    }

    /**
     * Borra las de la serie que empiezan en {@code from} o después (ahora, o un instante posterior al regenerar desde una ocurrencia); solo
     * las no desprendidas si {@code onlyAttached}; nunca {@code keepId}. Devuelve cuántas.
     */
    @Transactional
    public int deleteFutureOfSeries(UUID seriesId, Instant from, boolean onlyAttached, UUID keepId) {
        String sql = "DELETE FROM event WHERE series_id = :s AND starts_at >= :from" + (onlyAttached ? " AND NOT detached" : "")
                + (keepId != null ? " AND id <> :keep" : "");
        var q = jdbc.sql(sql).param("s", seriesId).param("from", odt(from));
        if (keepId != null) q = q.param("keep", keepId);
        return q.update();
    }

    /**
     * La audiencia (cohorte o paralelo, a lo sumo uno) de las ocurrencias de la serie que empiezan en {@code from} o después,
     * desprendidas incluidas (la audiencia de una serie es una sola; las pasadas conservan la suya). Devuelve cuántas.
     */
    @Transactional
    public int setAudienceFrom(UUID seriesId, Instant from, UUID cohortId, UUID groupId) {
        return jdbc.sql("UPDATE event SET cohort_id = :c, group_id = :g, updated_at = now() WHERE series_id = :s AND starts_at >= :from")
                .param("s", seriesId).param("from", odt(from)).param("c", cohortId).param("g", groupId).update();
    }

    /**
     * Como {@link #setAudienceFrom}, para la unidad (sección) del curso, pero la unidad se comporta como el título: la reciben solo las
     * ocurrencias no desprendidas desde {@code from}; una desprendida conserva la suya.
     */
    @Transactional
    public int setSectionFrom(UUID seriesId, Instant from, UUID sectionId) {
        return jdbc.sql("UPDATE event SET section_id = :sec, updated_at = now() WHERE series_id = :s AND starts_at >= :from AND NOT detached")
                .param("s", seriesId).param("from", odt(from)).param("sec", sectionId).update();
    }

    @Transactional(readOnly = true)
    public Optional<Row> lastOfSeries(UUID seriesId) {
        return jdbc.sql(SELECT + " WHERE series_id = :s ORDER BY starts_at DESC, id DESC LIMIT 1").param("s", seriesId).query(EventStore::map).optional();
    }

    @Transactional(readOnly = true)
    public int countOfSeries(UUID seriesId) {
        return jdbc.sql("SELECT count(*) FROM event WHERE series_id = :s").param("s", seriesId).query(Integer.class).single();
    }

    private static OffsetDateTime odt(Instant i) { return i == null ? null : i.atOffset(ZoneOffset.UTC); }
    private static Instant instant(ResultSet rs, String col) throws SQLException { var v = rs.getObject(col, OffsetDateTime.class); return v == null ? null : v.toInstant(); }

    private static Row map(ResultSet rs, int i) throws SQLException {
        return new Row(rs.getObject("id", UUID.class), rs.getObject("course_id", UUID.class), rs.getString("title"), rs.getString("description"),
                instant(rs, "starts_at"), rs.getInt("duration_minutes"), rs.getString("timezone"), rs.getString("location_kind"),
                rs.getString("location_url"), rs.getString("location_address"), rs.getObject("cover_asset_id", UUID.class),
                rs.getObject("created_by", UUID.class), instant(rs, "created_at"), instant(rs, "updated_at"), rs.getInt("sequence"),
                instant(rs, "reminder_sent_at"), rs.getObject("series_id", UUID.class), rs.getObject("series_date", LocalDate.class),
                rs.getBoolean("detached"), rs.getObject("cohort_id", UUID.class), rs.getObject("group_id", UUID.class),
                rs.getObject("section_id", UUID.class), rs.getString("meeting_provider"),
                rs.getObject("meeting_id", UUID.class), instant(rs, "meeting_live_since"));
    }
}
