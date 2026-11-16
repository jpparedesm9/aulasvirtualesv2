package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionData;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Los intentos ({@code quiz_attempt}) y la foto de sus preguntas ({@code quiz_attempt_question}); RLS forzada. Cada método corre en
 * la transacción en curso. La identidad de una pregunta del intento es su {@code position} (y {@code question_id}/{@code question_version});
 * solo los informes leen {@code slot_id} ({@link #slotPositions}: las columnas del CSV y las estadísticas, que no deben seguir el
 * barajado), y el PUT de la estructura lo deja en NULL en los intentos de vista previa.
 */
@Component
class AttemptStore {

    /** Un intento. {@code deadlineAt} nula: sin límite de tiempo ni cierre. {@code rawPoints}/{@code rawMax}: al enviarlo. */
    record Attempt(UUID id, UUID itemId, UUID courseId, UUID userId, int number, String state, boolean preview, Instant startedAt,
                   Instant deadlineAt, Instant submittedAt, BigDecimal rawPoints, BigDecimal rawMax) {

        static final String IN_PROGRESS = "IN_PROGRESS";
        static final String NEEDS_GRADING = "NEEDS_GRADING";
        static final String GRADED = "GRADED";

        boolean inProgress() { return IN_PROGRESS.equals(state); }

        /** Pasó su hora límite: ya no admite respuestas y se envía con lo guardado. */
        boolean overdue(Instant now) { return deadlineAt != null && now.isAfter(deadlineAt); }
    }

    /**
     * La foto de una pregunta tal como se mostró, con su clave ({@code data} completo). {@code images}: ids de assets, la forma que leen
     * {@code BankStore.imageReferenced} y {@code QuizStore.deleteAttempts} ({@code snapshot -> 'images'}).
     */
    record Snapshot(QuestionType type, String name, String textMd, List<UUID> images, String generalFeedbackMd, QuestionData data) { }

    /**
     * El orden del intento ({@link AttemptKeys}): {@code order}, las opciones (opción múltiple), los elementos (ordenar) o los pares (sus
     * enunciados, en emparejar); {@code answers}, las respuestas de emparejar barajadas (sin el par). Cada una con su clave opaca del
     * intento ({@code key}, lo único que ve el estudiante) y su referencia en la pregunta ({@code ref}: el id del banco, o el texto de
     * la respuesta de emparejar).
     */
    record OptionOrder(List<Key> order, List<Key> answers) {
        record Key(String key, String ref) { }
    }

    /**
     * Una pregunta del intento con la respuesta guardada (JSON de {@code Response}, o nula) y, al enviarlo, su corrección;
     * {@code manual}: la calificó a mano el personal (recalificar no la toca).
     */
    record QuestionRow(UUID id, int position, int page, UUID questionId, int questionVersion, Snapshot snapshot, OptionOrder optionOrder,
                       BigDecimal pointsMax, String response, int seq, boolean flagged, BigDecimal fraction, BigDecimal points,
                       String comment, boolean manual) { }

    /** Pregunta para la foto de un intento nuevo. */
    record NewQuestion(int position, int page, UUID slotId, UUID questionId, int version, Snapshot snapshot, OptionOrder optionOrder,
                       BigDecimal pointsMax) { }

    /** Una pregunta del banco con su versión, para la foto. */
    record BankQuestion(UUID id, int version, Snapshot snapshot) { }

    private static final String SELECT = """
            SELECT id, item_id, course_id, user_id, number, state, preview, started_at, deadline_at, submitted_at, raw_points, raw_max
              FROM quiz_attempt""";

    private static final String QUESTION_COLUMNS = """
            id, position, page, question_id, question_version, snapshot, option_order, points_max, response, seq, flagged,
                   fraction, points, comment, manual""";

    private static final String SELECT_QUESTION = "SELECT " + QUESTION_COLUMNS + " FROM quiz_attempt_question";

    private final JdbcTemplate template;
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    AttemptStore(JdbcTemplate template, ObjectMapper json) {
        this.template = template;
        this.jdbc = JdbcClient.create(template);
        this.json = json;
    }

    // ------------------------------------------------------------------ bloqueos

    /** {@code FOR KEY SHARE} del ítem, primero de todo (el borrado del ítem toma {@code FOR UPDATE}); falso si ya no existe. */
    @Transactional
    boolean lockItemKeyShare(UUID itemId) {
        return !jdbc.sql("SELECT 1 FROM course_item WHERE id = :item FOR KEY SHARE").param("item", itemId).query(Integer.class).list().isEmpty();
    }

    /** Serializa los inicios de una misma persona en un cuestionario (doble clic, dos pestañas): nunca dos intentos en curso. */
    @Transactional
    void lockPerson(UUID itemId, UUID userId) {
        template.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", (ResultSetExtractor<Void>) rs -> null,
                "quiz-attempt:" + itemId + ":" + userId);
    }

    // ------------------------------------------------------------------ intentos

    @Transactional(readOnly = true)
    Optional<Attempt> find(UUID id) {
        return jdbc.sql(SELECT + " WHERE id = :id").param("id", id).query(this::attempt).optional();
    }

    /** Como {@link #find} y bloquea el intento: respuestas, marcas y envío del mismo intento se serializan. */
    @Transactional
    Optional<Attempt> findForUpdate(UUID id) {
        return jdbc.sql(SELECT + " WHERE id = :id FOR UPDATE").param("id", id).query(this::attempt).optional();
    }

    /** El intento en curso de la persona (como mucho uno: {@code quiz_attempt_open_uq}), bloqueado. */
    @Transactional
    Optional<Attempt> inProgressForUpdate(UUID itemId, UUID userId) {
        return jdbc.sql(SELECT + " WHERE item_id = :item AND user_id = :user AND state = 'IN_PROGRESS' FOR UPDATE")
                .param("item", itemId).param("user", userId).query(this::attempt).optional();
    }

    /** Los intentos de la persona, reales o de vista previa, por número. */
    @Transactional(readOnly = true)
    List<Attempt> attemptsOf(UUID itemId, UUID userId, boolean preview) {
        return jdbc.sql(SELECT + " WHERE item_id = :item AND user_id = :user AND preview = :preview ORDER BY number")
                .param("item", itemId).param("user", userId).param("preview", preview).query(this::attempt).list();
    }

    @Transactional(readOnly = true)
    int nextNumber(UUID itemId, UUID userId, boolean preview) {
        return jdbc.sql("SELECT coalesce(max(number), 0) + 1 FROM quiz_attempt WHERE item_id = :item AND user_id = :user AND preview = :preview")
                .param("item", itemId).param("user", userId).param("preview", preview).query(Integer.class).single();
    }

    /** Cuántas veces salió cada pregunta en los intentos anteriores de la persona en este cuestionario. */
    @Transactional(readOnly = true)
    Map<UUID, Integer> seenCounts(UUID itemId, UUID userId) {
        Map<UUID, Integer> out = new HashMap<>();
        jdbc.sql("""
                SELECT aq.question_id, count(*) AS n FROM quiz_attempt a JOIN quiz_attempt_question aq ON aq.attempt_id = a.id
                 WHERE a.item_id = :item AND a.user_id = :user GROUP BY aq.question_id""")
                .param("item", itemId).param("user", userId)
                .query(rs -> { out.put(rs.getObject("question_id", UUID.class), rs.getInt("n")); });
        return out;
    }

    /** Las candidatas del azar de cada categoría ({@link QuizStore#RANDOM_CANDIDATE}), en un orden estable. */
    @Transactional(readOnly = true)
    Map<UUID, List<UUID>> randomCandidates(UUID itemId, Collection<UUID> categoryIds) {
        Map<UUID, List<UUID>> out = new LinkedHashMap<>();
        if (categoryIds.isEmpty()) return out;
        jdbc.sql("SELECT q.category_id, q.id FROM quiz_question q WHERE q.category_id IN (:categories) AND " + QuizStore.RANDOM_CANDIDATE
                        + " ORDER BY q.id")
                .param("categories", List.copyOf(categoryIds)).param("item", itemId)
                .query(rs -> {
                    out.computeIfAbsent(rs.getObject("category_id", UUID.class), k -> new java.util.ArrayList<>())
                            .add(rs.getObject("id", UUID.class));
                });
        return out;
    }

    /** Las preguntas del banco (archivadas o no: una fija archivada sigue en el cuestionario), con su versión vigente. */
    @Transactional(readOnly = true)
    Map<UUID, BankQuestion> bankQuestions(Collection<UUID> ids) {
        Map<UUID, BankQuestion> out = new HashMap<>();
        if (ids.isEmpty()) return out;
        jdbc.sql("SELECT id, type, name, text_md, images, general_feedback_md, data, version FROM quiz_question WHERE id IN (:ids)")
                .param("ids", List.copyOf(ids))
                .query(rs -> {
                    UUID id = rs.getObject("id", UUID.class);
                    List<UUID> images = List.of(json.readValue(rs.getString("images"), UUID[].class));
                    Snapshot s = new Snapshot(QuestionType.valueOf(rs.getString("type")), rs.getString("name"), rs.getString("text_md"),
                            images, rs.getString("general_feedback_md"), json.readValue(rs.getString("data"), QuestionData.class));
                    out.put(id, new BankQuestion(id, rs.getInt("version"), s));
                });
        return out;
    }

    @Transactional
    void insert(Attempt a, List<NewQuestion> questions) {
        UUID tenant = TenantContext.require();
        jdbc.sql("""
                INSERT INTO quiz_attempt (id, tenant_id, item_id, course_id, user_id, number, state, preview, started_at, deadline_at)
                VALUES (:id, :tenant, :item, :course, :user, :number, 'IN_PROGRESS', :preview, :started, :deadline)""")
                .param("id", a.id()).param("tenant", tenant).param("item", a.itemId()).param("course", a.courseId())
                .param("user", a.userId()).param("number", a.number()).param("preview", a.preview())
                .param("started", odt(a.startedAt())).param("deadline", odt(a.deadlineAt())).update();
        for (NewQuestion q : questions) {
            jdbc.sql("""
                    INSERT INTO quiz_attempt_question (id, tenant_id, attempt_id, position, page, slot_id, question_id, question_version,
                                                       snapshot, option_order, points_max)
                    VALUES (:id, :tenant, :attempt, :position, :page, :slot, :question, :version, CAST(:snapshot AS jsonb),
                            CAST(:order AS jsonb), :points)""")
                    .param("id", UUID.randomUUID()).param("tenant", tenant).param("attempt", a.id()).param("position", q.position())
                    .param("page", q.page()).param("slot", q.slotId()).param("question", q.questionId()).param("version", q.version())
                    .param("snapshot", json.writeValueAsString(q.snapshot()))
                    .param("order", q.optionOrder() == null ? null : json.writeValueAsString(q.optionOrder()))
                    .param("points", q.pointsMax()).update();
        }
    }

    /** Lo deja enviado: estado ({@code NEEDS_GRADING} o {@code GRADED}), hora y puntos. */
    @Transactional
    void finish(UUID attemptId, String state, Instant submittedAt, BigDecimal rawPoints, BigDecimal rawMax) {
        jdbc.sql("""
                UPDATE quiz_attempt SET state = :state, submitted_at = :at, raw_points = :points, raw_max = :max
                 WHERE id = :id AND state = 'IN_PROGRESS'""")
                .param("state", state).param("at", odt(submittedAt)).param("points", rawPoints).param("max", rawMax)
                .param("id", attemptId).update();
    }

    // ------------------------------------------------------------------ tareas periódicas

    /** Hasta {@code limit} intentos en curso (reales o de vista previa) cuya hora límite ya llegó, los más antiguos primero (por el índice). */
    @Transactional(readOnly = true)
    List<UUID> overdueIds(Instant now, int limit) {
        return jdbc.sql("SELECT id FROM quiz_attempt WHERE state = 'IN_PROGRESS' AND deadline_at <= :now ORDER BY deadline_at, id LIMIT :limit")
                .param("now", odt(now)).param("limit", limit).query(UUID.class).list();
    }

    /** Los cursos con algún intento en curso. */
    @Transactional(readOnly = true)
    List<UUID> coursesInProgress() {
        return jdbc.sql("SELECT DISTINCT course_id FROM quiz_attempt WHERE state = 'IN_PROGRESS'").query(UUID.class).list();
    }

    /** Hasta {@code limit} intentos en curso de esos cursos. */
    @Transactional(readOnly = true)
    List<UUID> inProgressIn(Collection<UUID> courseIds, int limit) {
        if (courseIds.isEmpty() || limit <= 0) return List.of();
        return jdbc.sql("""
                SELECT id FROM quiz_attempt WHERE state = 'IN_PROGRESS' AND course_id = ANY(CAST(:courses AS uuid[])) ORDER BY id LIMIT :limit""")
                .param("courses", courseIds.toArray(UUID[]::new)).param("limit", limit).query(UUID.class).list();
    }

    // ------------------------------------------------------------------ informe, calificación manual y recalificación

    /** Los intentos reales (nunca los de vista previa) del cuestionario, en cualquier estado. */
    @Transactional(readOnly = true)
    List<Attempt> realAttempts(UUID itemId) {
        return jdbc.sql(SELECT + " WHERE item_id = :item AND NOT preview ORDER BY user_id, number").param("item", itemId)
                .query(this::attempt).list();
    }

    /** Los intentos reales ya enviados del cuestionario en los que salió esa pregunta del banco. */
    @Transactional(readOnly = true)
    List<UUID> submittedWithQuestion(UUID itemId, UUID questionId) {
        return jdbc.sql("""
                SELECT DISTINCT a.id FROM quiz_attempt a JOIN quiz_attempt_question aq ON aq.attempt_id = a.id
                 WHERE a.item_id = :item AND NOT a.preview AND a.state <> 'IN_PROGRESS' AND aq.question_id = :question ORDER BY a.id""")
                .param("item", itemId).param("question", questionId).query(UUID.class).list();
    }

    /** Esos intentos, por id; con {@code forUpdate}, bloqueados en orden de id (dos recalificaciones nunca se cruzan). */
    @Transactional
    List<Attempt> attempts(Collection<UUID> ids, boolean forUpdate) {
        if (ids.isEmpty()) return List.of();
        return jdbc.sql(SELECT + " WHERE id = ANY(CAST(:ids AS uuid[])) ORDER BY id" + (forUpdate ? " FOR UPDATE" : ""))
                .param("ids", ids.toArray(UUID[]::new)).query(this::attempt).list();
    }

    /** Las preguntas de esos intentos, por intento y posición. */
    @Transactional(readOnly = true)
    Map<UUID, List<QuestionRow>> questionsOf(Collection<UUID> attemptIds) {
        return questionsWhere(attemptIds, "TRUE", Map.of());
    }

    /** Las filas de una pregunta del banco en esos intentos. */
    @Transactional(readOnly = true)
    Map<UUID, List<QuestionRow>> questionsOf(Collection<UUID> attemptIds, UUID questionId) {
        return questionsWhere(attemptIds, "question_id = :question", Map.of("question", questionId));
    }

    /** La pregunta de esa posición en esos intentos. */
    @Transactional(readOnly = true)
    Map<UUID, List<QuestionRow>> questionsAt(Collection<UUID> attemptIds, int position) {
        return questionsWhere(attemptIds, "position = :position", Map.of("position", position));
    }

    /**
     * La posición de la casilla ({@code quiz_slot.position}) de cada pregunta de esos intentos, por id de su fila; sin las que no tienen
     * casilla (vistas previas tras cambiar la estructura). Con el barajado, la posición del intento cambia de un estudiante a otro y la
     * de la casilla no: la estructura se bloquea con el primer intento real.
     */
    @Transactional(readOnly = true)
    Map<UUID, Integer> slotPositions(Collection<UUID> attemptIds) {
        Map<UUID, Integer> out = new HashMap<>();
        if (attemptIds.isEmpty()) return out;
        jdbc.sql("""
                SELECT aq.id, s.position FROM quiz_attempt_question aq JOIN quiz_slot s ON s.id = aq.slot_id
                 WHERE aq.attempt_id = ANY(CAST(:ids AS uuid[]))""")
                .param("ids", attemptIds.toArray(UUID[]::new))
                .query((ResultSet rs) -> { out.put(rs.getObject("id", UUID.class), rs.getInt("position")); });
        return out;
    }

    /** Los ensayos aún sin calificar de esos intentos. */
    @Transactional(readOnly = true)
    Map<UUID, List<QuestionRow>> pendingEssays(Collection<UUID> attemptIds) {
        return questionsWhere(attemptIds, "snapshot ->> 'type' = 'ESSAY' AND fraction IS NULL", Map.of());
    }

    /** {@code condition}: un fragmento SQL fijo de esta clase, nunca entrada de la petición. */
    private Map<UUID, List<QuestionRow>> questionsWhere(Collection<UUID> attemptIds, String condition, Map<String, Object> params) {
        Map<UUID, List<QuestionRow>> out = new LinkedHashMap<>();
        if (attemptIds.isEmpty()) return out;
        jdbc.sql("SELECT attempt_id, " + QUESTION_COLUMNS + " FROM quiz_attempt_question WHERE attempt_id = ANY(CAST(:ids AS uuid[])) AND "
                        + condition + " ORDER BY attempt_id, position")
                .param("ids", attemptIds.toArray(UUID[]::new)).params(params)
                .query((ResultSet rs) -> {
                    out.computeIfAbsent(rs.getObject("attempt_id", UUID.class), k -> new java.util.ArrayList<>()).add(question(rs, 0));
                });
        return out;
    }

    /** La calificación a mano de una pregunta: fracción, puntos y comentario, con quién y cuándo. */
    @Transactional
    void gradeManually(UUID questionRowId, BigDecimal fraction, BigDecimal points, String comment, UUID graderId, Instant at) {
        jdbc.sql("""
                UPDATE quiz_attempt_question SET fraction = :fraction, points = :points, comment = :comment, manual = true,
                       graded_by = :grader, graded_at = :at
                 WHERE id = :id""")
                .param("fraction", fraction).param("points", points).param("comment", comment).param("grader", graderId)
                .param("at", odt(at)).param("id", questionRowId).update();
    }

    /**
     * Recalificar una pregunta no calificada a mano: reemplaza {@code data} en su foto, anota la versión de la pregunta de la que salen
     * ({@code question_version}) y deja la fracción y los puntos nuevos; {@code gradedAt} solo si los puntos cambiaron (nula: se conserva).
     */
    @Transactional
    void regrade(UUID questionRowId, String dataJson, int questionVersion, BigDecimal fraction, BigDecimal points, Instant gradedAt) {
        jdbc.sql("""
                UPDATE quiz_attempt_question SET snapshot = jsonb_set(snapshot, '{data}', CAST(:data AS jsonb)), question_version = :version,
                       fraction = :fraction, points = :points, graded_at = COALESCE(:at, graded_at)
                 WHERE id = :id AND NOT manual""")
                .param("data", dataJson).param("version", questionVersion).param("fraction", fraction).param("points", points)
                .param("at", odt(gradedAt)).param("id", questionRowId).update();
    }

    /** Estado y puntos de un intento ya enviado, tras calificar a mano o recalificar. */
    @Transactional
    void updateResult(UUID attemptId, String state, BigDecimal rawPoints) {
        jdbc.sql("UPDATE quiz_attempt SET state = :state, raw_points = :points WHERE id = :id AND state <> 'IN_PROGRESS'")
                .param("state", state).param("points", rawPoints).param("id", attemptId).update();
    }

    /** Una fila del historial de calificación ({@code MANUAL} o {@code REGRADE}); solo se inserta, nunca se cambia ni se borra. */
    @Transactional
    void history(UUID questionRowId, UUID attemptId, String beforeJson, String afterJson, String source, UUID actorId, Instant at) {
        jdbc.sql("""
                INSERT INTO quiz_grade_history (id, tenant_id, attempt_question_id, attempt_id, before, after, source, actor_id, at)
                VALUES (:id, :tenant, :row, :attempt, CAST(:before AS jsonb), CAST(:after AS jsonb), :source, :actor, :at)""")
                .param("id", UUID.randomUUID()).param("tenant", TenantContext.require()).param("row", questionRowId)
                .param("attempt", attemptId).param("before", beforeJson).param("after", afterJson).param("source", source)
                .param("actor", actorId).param("at", odt(at)).update();
    }

    /** Quienes tienen algún intento real enviado (por calificar o calificado) en el cuestionario. */
    @Transactional(readOnly = true)
    Set<UUID> submitterIds(UUID itemId) {
        return new HashSet<>(jdbc.sql("SELECT DISTINCT user_id FROM quiz_attempt WHERE item_id = :item AND NOT preview AND state <> 'IN_PROGRESS'")
                .param("item", itemId).query(UUID.class).list());
    }

    /**
     * Borra los intentos de vista previa empezados antes de {@code before} (con sus preguntas, en cascada) y devuelve cuántos. Las
     * imágenes que solo guardaban sus fotos las recoge el barrido diario de imágenes.
     */
    @Transactional
    int deletePreviewsStartedBefore(Instant before) {
        return jdbc.sql("DELETE FROM quiz_attempt WHERE preview AND started_at < :before").param("before", odt(before)).update();
    }

    // ------------------------------------------------------------------ preguntas del intento

    @Transactional(readOnly = true)
    List<QuestionRow> questions(UUID attemptId) {
        return jdbc.sql(SELECT_QUESTION + " WHERE attempt_id = :attempt ORDER BY position").param("attempt", attemptId)
                .query(this::question).list();
    }

    @Transactional(readOnly = true)
    Optional<QuestionRow> question(UUID attemptId, int position) {
        return jdbc.sql(SELECT_QUESTION + " WHERE attempt_id = :attempt AND position = :position")
                .param("attempt", attemptId).param("position", position).query(this::question).optional();
    }

    /**
     * Guarda la respuesta solo si {@code seq} es mayor que la guardada (la comparación la hace la base, así dos escrituras con la misma
     * secuencia no ganan las dos); falso si la guardada es igual o más nueva.
     */
    @Transactional
    boolean saveAnswer(UUID attemptId, int position, String responseJson, int seq, Instant at) {
        return jdbc.sql("""
                UPDATE quiz_attempt_question SET response = CAST(:response AS jsonb), seq = :seq, saved_at = :at
                 WHERE attempt_id = :attempt AND position = :position AND seq < :seq""")
                .param("response", responseJson).param("seq", seq).param("at", odt(at)).param("attempt", attemptId)
                .param("position", position).update() > 0;
    }

    /** Marca o desmarca la pregunta para revisar; falso si no existe esa posición. */
    @Transactional
    boolean setFlag(UUID attemptId, int position, boolean flagged) {
        return jdbc.sql("UPDATE quiz_attempt_question SET flagged = :flagged WHERE attempt_id = :attempt AND position = :position")
                .param("flagged", flagged).param("attempt", attemptId).param("position", position).update() > 0;
    }

    /** La corrección automática al enviar: fracción y puntos (nulos si la pregunta se califica a mano o no puntúa). */
    @Transactional
    void grade(UUID questionRowId, BigDecimal fraction, BigDecimal points) {
        jdbc.sql("UPDATE quiz_attempt_question SET fraction = :fraction, points = :points WHERE id = :id")
                .param("fraction", fraction).param("points", points).param("id", questionRowId).update();
    }

    // ------------------------------------------------------------------ mapeo

    private Attempt attempt(ResultSet rs, int n) throws SQLException {
        return new Attempt(rs.getObject("id", UUID.class), rs.getObject("item_id", UUID.class), rs.getObject("course_id", UUID.class),
                rs.getObject("user_id", UUID.class), rs.getInt("number"), rs.getString("state"), rs.getBoolean("preview"),
                instant(rs, "started_at"), instant(rs, "deadline_at"), instant(rs, "submitted_at"), rs.getBigDecimal("raw_points"),
                rs.getBigDecimal("raw_max"));
    }

    private QuestionRow question(ResultSet rs, int n) throws SQLException {
        String order = rs.getString("option_order");
        return new QuestionRow(rs.getObject("id", UUID.class), rs.getInt("position"), rs.getInt("page"),
                rs.getObject("question_id", UUID.class), rs.getInt("question_version"),
                json.readValue(rs.getString("snapshot"), Snapshot.class), order == null ? null : json.readValue(order, OptionOrder.class),
                rs.getBigDecimal("points_max"), rs.getString("response"), rs.getInt("seq"), rs.getBoolean("flagged"),
                rs.getBigDecimal("fraction"), rs.getBigDecimal("points"), rs.getString("comment"), rs.getBoolean("manual"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime v = rs.getObject(column, OffsetDateTime.class);
        return v == null ? null : v.toInstant();
    }

    private static OffsetDateTime odt(Instant i) { return i == null ? null : i.atOffset(ZoneOffset.UTC); }
}
