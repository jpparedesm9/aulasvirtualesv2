package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.quiz.internal.QuizRules.Review;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.math.BigDecimal;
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
import tools.jackson.databind.ObjectMapper;

/**
 * El cuestionario: configuración (quiz_activity, 1:1 con su ítem QUIZ), casillas (quiz_slot) y excepciones (quiz_override); RLS
 * forzada. Como el resto de stores, cada método corre en la transacción en curso (la que lleva app.tenant_id a la conexión). Las filas
 * de otro curso de la institución se devuelven igual: quien llama compara el curso.
 */
@Component
public class QuizStore {

    /** La configuración con el curso de su ítem. {@code maxAttempts} nulo = ilimitados. */
    public record Config(UUID itemId, UUID courseId, Instant openAt, Instant closeAt, Integer timeLimitMinutes, Integer maxAttempts,
                         String gradeMethod, BigDecimal maxPoints, String password, boolean shuffleQuestions, boolean shuffleOptions,
                         String paging, Review review) {

        public QuizRules.Settings settings() {
            return new QuizRules.Settings(openAt, closeAt, timeLimitMinutes, maxAttempts);
        }
    }

    /** Una casilla: pregunta fija o categoría al azar, con su puntaje y página. */
    public record Slot(UUID id, int position, int page, UUID questionId, UUID randomCategoryId, BigDecimal points) { }

    /** Casilla con lo que se muestra de su pregunta fija o de su categoría. */
    record SlotRow(Slot slot, String questionName, QuestionType questionType, boolean questionArchived, String categoryName) { }

    /** Categoría de casillas al azar: cuántas casillas la piden y cuántas preguntas puede sacar de ella el azar. */
    record RandomNeed(UUID categoryId, String name, int needed, int available) { }

    /** Excepción de una persona. */
    public record OverrideRow(UUID userId, Instant openAt, Instant closeAt, Integer timeLimitMinutes, Integer maxAttempts) {

        public QuizRules.Override toRule() {
            return new QuizRules.Override(openAt, closeAt, timeLimitMinutes, maxAttempts);
        }
    }

    private static final String SELECT = """
            SELECT a.item_id, i.course_id, a.open_at, a.close_at, a.time_limit_minutes, a.max_attempts, a.grade_method, a.max_points,
                   a.password, a.shuffle_questions, a.shuffle_options, a.paging, a.review
              FROM quiz_activity a JOIN course_item i ON i.id = a.item_id""";

    /**
     * Candidatas del azar de una categoría para este cuestionario: preguntas no archivadas, que no son DESCRIPTION (no puntúa) y que
     * no están ya en una casilla fija del cuestionario (el intento no repite preguntas).
     */
    static final String RANDOM_CANDIDATE = """
            q.archived_at IS NULL AND q.type <> 'DESCRIPTION'
            AND NOT EXISTS (SELECT 1 FROM quiz_slot f WHERE f.item_id = :item AND f.question_id = q.id)""";

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    QuizStore(JdbcTemplate template, ObjectMapper json) {
        this.jdbc = JdbcClient.create(template);
        this.json = json;
    }

    // ------------------------------------------------------------------ configuración

    /** La fila de configuración con todos los valores por defecto de la columna. */
    @Transactional
    void insertDefaults(UUID itemId) {
        jdbc.sql("INSERT INTO quiz_activity (item_id, tenant_id) VALUES (:item, :tenant)")
                .param("item", itemId).param("tenant", TenantContext.require()).update();
    }

    /** El cuestionario de un ítem QUIZ (de cualquier curso de la institución: quien llama compara el curso). */
    @Transactional(readOnly = true)
    public Optional<Config> find(UUID itemId) {
        return jdbc.sql(SELECT + " WHERE a.item_id = :item").param("item", itemId).query(this::map).optional();
    }

    /**
     * Como {@link #find} y bloquea la configuración hasta el fin de la transacción: las ediciones de la configuración y de la estructura
     * se serializan entre sí y con el inicio de un intento (que la toma en modo compartido).
     */
    @Transactional
    Optional<Config> findForUpdate(UUID itemId) {
        return jdbc.sql(SELECT + " WHERE a.item_id = :item FOR UPDATE OF a").param("item", itemId).query(this::map).optional();
    }

    /**
     * Como {@link #find} con la configuración en modo compartido: empezar un intento (después del {@code FOR KEY SHARE} del ítem)
     * espera a una edición en curso de la configuración o de la estructura, sin serializarse con los demás inicios.
     */
    @Transactional
    Optional<Config> findForShare(UUID itemId) {
        return jdbc.sql(SELECT + " WHERE a.item_id = :item FOR SHARE OF a").param("item", itemId).query(this::map).optional();
    }

    @Transactional
    void update(Config c) {
        jdbc.sql("""
                UPDATE quiz_activity SET open_at = :open, close_at = :close, time_limit_minutes = :limit, max_attempts = :attempts,
                       grade_method = :method, max_points = :points, password = :password, shuffle_questions = :shuffleQuestions,
                       shuffle_options = :shuffleOptions, paging = :paging, review = CAST(:review AS jsonb), updated_at = now(),
                       reminder_sent_at = CASE WHEN close_at IS DISTINCT FROM :close THEN NULL ELSE reminder_sent_at END
                 WHERE item_id = :item""")
                .param("open", odt(c.openAt())).param("close", odt(c.closeAt())).param("limit", c.timeLimitMinutes())
                .param("attempts", c.maxAttempts()).param("method", c.gradeMethod()).param("points", c.maxPoints())
                .param("password", c.password()).param("shuffleQuestions", c.shuffleQuestions())
                .param("shuffleOptions", c.shuffleOptions()).param("paging", c.paging())
                .param("review", json.writeValueAsString(c.review())).param("item", c.itemId()).update();
    }

    // ------------------------------------------------------------------ calendario y recordatorio

    /** Cuestionarios del curso que cierran en {@code [from, to)}, por cierre. */
    @Transactional(readOnly = true)
    List<Config> closingBetween(UUID courseId, Instant from, Instant to) {
        return jdbc.sql(SELECT + " WHERE i.course_id = :course AND a.close_at >= :from AND a.close_at < :to ORDER BY a.close_at, a.item_id")
                .param("course", courseId).param("from", odt(from)).param("to", odt(to)).query(this::map).list();
    }

    /** Cuestionarios de la institución que cierran dentro de {@code lead} y sin recordatorio enviado. */
    @Transactional(readOnly = true)
    List<Config> reminderCandidates(Instant now, Duration lead) {
        return jdbc.sql(SELECT + " WHERE a.reminder_sent_at IS NULL AND a.close_at IS NOT NULL AND a.close_at > :now AND a.close_at <= :limit"
                        + " ORDER BY a.close_at, a.item_id")
                .param("now", odt(now)).param("limit", odt(now.plus(lead))).query(this::map).list();
    }

    /**
     * Marca el recordatorio como enviado; solo quien lo consigue (una fila) debe avisar. La actualización condicional bloquea la fila:
     * dos pasadas simultáneas (varias réplicas) no avisan dos veces. Cambiar el cierre lo vuelve a armar ({@link #update}).
     */
    @Transactional
    boolean claimReminder(UUID itemId, Instant now, Duration lead) {
        return jdbc.sql("""
                UPDATE quiz_activity SET reminder_sent_at = :now
                 WHERE item_id = :item AND reminder_sent_at IS NULL AND close_at IS NOT NULL AND close_at > :now AND close_at <= :limit""")
                .param("now", odt(now)).param("limit", odt(now.plus(lead))).param("item", itemId).update() == 1;
    }

    /** Una excepción con cierre propio en la ventana del recordatorio, sin avisar. */
    record OverrideReminder(UUID itemId, UUID courseId, UUID userId) { }

    /** Excepciones de la institución cuyo cierre propio cae dentro de {@code lead} y sin recordatorio enviado. */
    @Transactional(readOnly = true)
    List<OverrideReminder> overrideReminderCandidates(Instant now, Duration lead) {
        return jdbc.sql("""
                SELECT o.item_id, i.course_id, o.user_id FROM quiz_override o JOIN course_item i ON i.id = o.item_id
                 WHERE o.reminder_sent_at IS NULL AND o.close_at IS NOT NULL AND o.close_at > :now AND o.close_at <= :limit
                 ORDER BY o.close_at, o.item_id, o.user_id""")
                .param("now", odt(now)).param("limit", odt(now.plus(lead)))
                .query((rs, n) -> new OverrideReminder(rs.getObject("item_id", UUID.class), rs.getObject("course_id", UUID.class),
                        rs.getObject("user_id", UUID.class))).list();
    }

    /** Como {@link #claimReminder} para la excepción de la persona: solo quien consigue la fila avisa. */
    @Transactional
    boolean claimOverrideReminder(UUID itemId, UUID userId, Instant now, Duration lead) {
        return jdbc.sql("""
                UPDATE quiz_override SET reminder_sent_at = :now
                 WHERE item_id = :item AND user_id = :user AND reminder_sent_at IS NULL AND close_at IS NOT NULL
                   AND close_at > :now AND close_at <= :limit""")
                .param("now", odt(now)).param("limit", odt(now.plus(lead))).param("item", itemId).param("user", userId).update() == 1;
    }

    /** Quienes ya recibieron el recordatorio de su excepción en este cuestionario: el recordatorio general no se lo repite. */
    @Transactional(readOnly = true)
    Set<UUID> overrideRemindedUsers(UUID itemId) {
        return new java.util.HashSet<>(jdbc.sql("SELECT user_id FROM quiz_override WHERE item_id = :item AND reminder_sent_at IS NOT NULL")
                .param("item", itemId).query(UUID.class).list());
    }

    /**
     * Marca como avisadas las excepciones del cuestionario con cierre en la ventana: el recordatorio general ya llegó a esas personas,
     * así que el suyo propio no las avisa dos veces.
     */
    @Transactional
    void markOverrideRemindersSent(UUID itemId, Collection<UUID> userIds, Instant now) {
        if (userIds.isEmpty()) return;
        jdbc.sql("UPDATE quiz_override SET reminder_sent_at = :now WHERE item_id = :item AND user_id IN (:users) AND reminder_sent_at IS NULL")
                .param("now", odt(now)).param("item", itemId).param("users", userIds).update();
    }

    /** Intentos reales (no de vista previa) del cuestionario; con uno ya, la estructura queda bloqueada. */
    @Transactional(readOnly = true)
    public int realAttempts(UUID itemId) {
        return jdbc.sql("SELECT count(*) FROM quiz_attempt WHERE item_id = :item AND NOT preview")
                .param("item", itemId).query(Integer.class).single();
    }

    // ------------------------------------------------------------------ estructura

    @Transactional(readOnly = true)
    List<SlotRow> slots(UUID itemId) {
        return jdbc.sql("""
                SELECT s.id, s.position, s.page, s.question_id, s.random_category_id, s.points,
                       q.name AS question_name, q.type AS question_type, q.archived_at IS NOT NULL AS archived, c.name AS category_name
                  FROM quiz_slot s
                  LEFT JOIN quiz_question q ON q.id = s.question_id
                  LEFT JOIN quiz_question_category c ON c.id = s.random_category_id
                 WHERE s.item_id = :item ORDER BY s.position""")
                .param("item", itemId)
                .query((rs, n) -> new SlotRow(slot(rs), rs.getString("question_name"),
                        rs.getString("question_type") == null ? null : QuestionType.valueOf(rs.getString("question_type")),
                        rs.getBoolean("archived"), rs.getString("category_name")))
                .list();
    }

    /** Reemplaza todas las casillas (en el orden dado: la posición es el índice). */
    @Transactional
    void replaceSlots(UUID itemId, List<Slot> slots) {
        jdbc.sql("DELETE FROM quiz_slot WHERE item_id = :item").param("item", itemId).update();
        UUID tenant = TenantContext.require();
        for (Slot s : slots) {
            jdbc.sql("""
                    INSERT INTO quiz_slot (id, tenant_id, item_id, position, page, question_id, random_category_id, points)
                    VALUES (:id, :tenant, :item, :position, :page, :question, :category, :points)""")
                    .param("id", s.id()).param("tenant", tenant).param("item", itemId).param("position", s.position())
                    .param("page", s.page()).param("question", s.questionId()).param("category", s.randomCategoryId())
                    .param("points", s.points()).update();
        }
    }

    /** Categorías de las casillas al azar, con cuántas casillas la piden y cuántas candidatas tiene ({@link #RANDOM_CANDIDATE}). */
    @Transactional(readOnly = true)
    List<RandomNeed> randomNeeds(UUID itemId) {
        return jdbc.sql("""
                SELECT c.id, c.name, n.needed,
                       (SELECT count(*) FROM quiz_question q WHERE q.category_id = c.id AND\s""" + RANDOM_CANDIDATE + """
                       ) AS available
                  FROM (SELECT random_category_id, count(*) AS needed FROM quiz_slot
                         WHERE item_id = :item AND random_category_id IS NOT NULL GROUP BY random_category_id) n
                  JOIN quiz_question_category c ON c.id = n.random_category_id
                 ORDER BY c.position, c.name, c.id""")
                .param("item", itemId)
                .query((rs, n) -> new RandomNeed(rs.getObject("id", UUID.class), rs.getString("name"), rs.getInt("needed"),
                        rs.getInt("available")))
                .list();
    }

    /**
     * Preguntas fijas posibles en el cuestionario {@code itemId}: las de {@code ids} que son del curso y no están archivadas, o que, archivadas,
     * ya están en su estructura (reenviar la lista con ellas no debe fallar; añadir una archivada nueva, sí). Con su tipo y puntaje por omisión.
     */
    @Transactional(readOnly = true)
    List<FixedCandidate> fixedCandidates(UUID courseId, UUID itemId, Collection<UUID> ids) {
        if (ids.isEmpty()) return List.of();
        return jdbc.sql("""
                SELECT id, type, default_points FROM quiz_question
                 WHERE course_id = :course AND id IN (:ids)
                   AND (archived_at IS NULL
                        OR id IN (SELECT question_id FROM quiz_slot WHERE item_id = :item AND question_id IS NOT NULL))""")
                .param("course", courseId).param("item", itemId).param("ids", List.copyOf(ids))
                .query((rs, n) -> new FixedCandidate(rs.getObject("id", UUID.class), QuestionType.valueOf(rs.getString("type")),
                        rs.getBigDecimal("default_points")))
                .list();
    }

    record FixedCandidate(UUID id, QuestionType type, BigDecimal defaultPoints) { }

    /** De {@code ids}, las categorías del curso. */
    @Transactional(readOnly = true)
    List<UUID> categoriesOf(UUID courseId, Collection<UUID> ids) {
        if (ids.isEmpty()) return List.of();
        return jdbc.sql("SELECT id FROM quiz_question_category WHERE course_id = :course AND id IN (:ids)")
                .param("course", courseId).param("ids", List.copyOf(ids)).query(UUID.class).list();
    }

    // ------------------------------------------------------------------ excepciones

    @Transactional(readOnly = true)
    List<OverrideRow> overrides(UUID itemId) {
        return jdbc.sql("""
                SELECT user_id, open_at, close_at, time_limit_minutes, max_attempts FROM quiz_override
                 WHERE item_id = :item ORDER BY user_id""")
                .param("item", itemId).query(QuizStore::override).list();
    }

    @Transactional(readOnly = true)
    public Optional<OverrideRow> override(UUID itemId, UUID userId) {
        return jdbc.sql("""
                SELECT user_id, open_at, close_at, time_limit_minutes, max_attempts FROM quiz_override
                 WHERE item_id = :item AND user_id = :user""")
                .param("item", itemId).param("user", userId).query(QuizStore::override).optional();
    }

    /** Crea o reemplaza entera la excepción de la persona (concurrente sin duplicar: UNIQUE (item_id, user_id)). */
    @Transactional
    void upsertOverride(UUID itemId, OverrideRow o) {
        jdbc.sql("""
                INSERT INTO quiz_override (id, tenant_id, item_id, user_id, open_at, close_at, time_limit_minutes, max_attempts)
                VALUES (:id, :tenant, :item, :user, :open, :close, :limit, :attempts)
                ON CONFLICT (item_id, user_id) DO UPDATE SET open_at = EXCLUDED.open_at, close_at = EXCLUDED.close_at,
                       time_limit_minutes = EXCLUDED.time_limit_minutes, max_attempts = EXCLUDED.max_attempts,
                       reminder_sent_at = CASE WHEN quiz_override.close_at IS DISTINCT FROM EXCLUDED.close_at THEN NULL
                                               ELSE quiz_override.reminder_sent_at END""")
                .param("id", UUID.randomUUID()).param("tenant", TenantContext.require()).param("item", itemId)
                .param("user", o.userId()).param("open", odt(o.openAt())).param("close", odt(o.closeAt()))
                .param("limit", o.timeLimitMinutes()).param("attempts", o.maxAttempts()).update();
    }

    @Transactional
    boolean deleteOverride(UUID itemId, UUID userId) {
        return jdbc.sql("DELETE FROM quiz_override WHERE item_id = :item AND user_id = :user")
                .param("item", itemId).param("user", userId).update() > 0;
    }

    // ------------------------------------------------------------------ borrado del ítem

    /**
     * Bloqueo exclusivo del ítem antes de borrarlo, como en las tareas. Contrato con los intentos (Tarea 8): empezar uno toma antes
     * {@code FOR KEY SHARE} sobre el ítem (y después la configuración en modo compartido); así espera a este bloqueo y ningún intento
     * nuevo escribe fotos entre la lectura de sus imágenes y el borrado.
     */
    @Transactional
    void lockItemForDelete(UUID itemId) {
        jdbc.sql("SELECT 1 FROM course_item WHERE id = :item FOR UPDATE").param("item", itemId).query(Integer.class).list();
    }

    /**
     * Borra los intentos del cuestionario (con sus preguntas e historial, en cascada) y devuelve las imágenes que guardaban sus fotos
     * ({@code snapshot.images}: lista de ids de assets, como {@code quiz_question.images}).
     */
    @Transactional
    List<UUID> deleteAttempts(UUID itemId) {
        List<UUID> images = jdbc.sql("""
                SELECT DISTINCT img FROM quiz_attempt a
                  JOIN quiz_attempt_question aq ON aq.attempt_id = a.id
                 CROSS JOIN LATERAL jsonb_array_elements_text(
                       CASE WHEN jsonb_typeof(aq.snapshot -> 'images') = 'array' THEN aq.snapshot -> 'images' ELSE '[]'::jsonb END) AS img
                 WHERE a.item_id = :item""")
                .param("item", itemId).query(String.class).list().stream().map(QuizStore::uuidOrNull).filter(u -> u != null).toList();
        jdbc.sql("DELETE FROM quiz_attempt WHERE item_id = :item").param("item", itemId).update();
        return images;
    }

    // ------------------------------------------------------------------ mapeo

    private Config map(ResultSet rs, int n) throws SQLException {
        Integer limit = rs.getObject("time_limit_minutes", Integer.class);
        Integer attempts = rs.getObject("max_attempts", Integer.class);
        return new Config(rs.getObject("item_id", UUID.class), rs.getObject("course_id", UUID.class), instant(rs, "open_at"),
                instant(rs, "close_at"), limit, attempts, rs.getString("grade_method"), rs.getBigDecimal("max_points"),
                rs.getString("password"), rs.getBoolean("shuffle_questions"), rs.getBoolean("shuffle_options"), rs.getString("paging"),
                json.readValue(rs.getString("review"), Review.class));
    }

    private static Slot slot(ResultSet rs) throws SQLException {
        return new Slot(rs.getObject("id", UUID.class), rs.getInt("position"), rs.getInt("page"), rs.getObject("question_id", UUID.class),
                rs.getObject("random_category_id", UUID.class), rs.getBigDecimal("points"));
    }

    private static OverrideRow override(ResultSet rs, int n) throws SQLException {
        return new OverrideRow(rs.getObject("user_id", UUID.class), instant(rs, "open_at"), instant(rs, "close_at"),
                rs.getObject("time_limit_minutes", Integer.class), rs.getObject("max_attempts", Integer.class));
    }

    private static UUID uuidOrNull(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime v = rs.getObject(column, OffsetDateTime.class);
        return v == null ? null : v.toInstant();
    }

    private static OffsetDateTime odt(Instant i) { return i == null ? null : i.atOffset(ZoneOffset.UTC); }
}
