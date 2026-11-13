package cloud.aulasvirtuales.lms.quiz.internal;

import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionData;
import cloud.aulasvirtuales.lms.quiz.internal.grading.QuestionType;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Banco de preguntas (quiz_question_category y quiz_question; RLS forzada). Como el resto de stores, cada método corre en la
 * transacción en curso (la que lleva app.tenant_id a la conexión). Las filas de otro curso de la institución se devuelven igual:
 * quien llama compara el curso.
 */
@Component
public class BankStore {

    /** Categoría con el número de preguntas activas (no archivadas). */
    public record Category(UUID id, UUID courseId, String name, int position, int questionCount) { }

    /** Pregunta tal como se guarda; {@code images}: ids de los assets {@code QUIZ_IMAGE}, en orden. */
    public record Question(UUID id, UUID courseId, UUID categoryId, QuestionType type, String name, String textMd, List<UUID> images,
                    BigDecimal defaultPoints, String generalFeedbackMd, QuestionData data, int version, Instant archivedAt,
                    String origin, Instant createdAt, Instant updatedAt) { }

    /** Una fila del listado y su clave de orden (para el cursor). */
    record Listed(Question question, String sortKey) { }

    /** Un cuestionario (ítem QUIZ) con su título. */
    record QuizRef(UUID itemId, String title) { }

    /** Un curso de la institución con su nodo (para comprobar permisos). */
    record CourseRef(UUID id, long nodeId, String shortName, String fullName) { }

    static final String GENERAL = "General";

    private static final String SELECT_QUESTION = """
            SELECT id, course_id, category_id, type, name, text_md, images, default_points, general_feedback_md, data, version,
                   archived_at, origin, created_at, updated_at, lower(name) AS sort_key
              FROM quiz_question""";

    /** La pregunta la usa un cuestionario: una casilla fija o la foto de un intento (ninguna de las dos FK borra en cascada). */
    private static final String USED = """
            (EXISTS (SELECT 1 FROM quiz_slot s WHERE s.question_id = q.id)
             OR EXISTS (SELECT 1 FROM quiz_attempt_question aq WHERE aq.question_id = q.id))""";

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    BankStore(JdbcTemplate template, ObjectMapper json) {
        this.jdbc = JdbcClient.create(template);
        this.json = json;
    }

    // ------------------------------------------------------------------ categorías

    /** Crea «General» si el curso no tiene ninguna categoría; concurrente sin duplicar (UNIQUE (course_id, name)). */
    @Transactional
    public void ensureGeneral(UUID courseId) {
        jdbc.sql("""
                INSERT INTO quiz_question_category (id, tenant_id, course_id, name, position)
                SELECT :id, :tenant, :course, :name, 0
                 WHERE NOT EXISTS (SELECT 1 FROM quiz_question_category WHERE course_id = :course)
                ON CONFLICT (course_id, name) DO NOTHING""")
                .param("id", UUID.randomUUID()).param("tenant", TenantContext.require()).param("course", courseId)
                .param("name", GENERAL).update();
    }

    @Transactional(readOnly = true)
    List<Category> categories(UUID courseId) {
        return jdbc.sql("""
                SELECT c.id, c.course_id, c.name, c.position,
                       (SELECT count(*) FROM quiz_question q WHERE q.category_id = c.id AND q.archived_at IS NULL) AS n
                  FROM quiz_question_category c WHERE c.course_id = :course ORDER BY c.position, c.name, c.id""")
                .param("course", courseId).query(BankStore::category).list();
    }

    @Transactional(readOnly = true)
    public Optional<Category> category(UUID id) {
        return jdbc.sql("""
                SELECT c.id, c.course_id, c.name, c.position,
                       (SELECT count(*) FROM quiz_question q WHERE q.category_id = c.id AND q.archived_at IS NULL) AS n
                  FROM quiz_question_category c WHERE c.id = :id""")
                .param("id", id).query(BankStore::category).optional();
    }

    /** La categoría por omisión del curso: «General» o, si se renombró o borró, la primera. Vacía si el curso no tiene ninguna. */
    @Transactional(readOnly = true)
    public Optional<UUID> defaultCategory(UUID courseId) {
        return jdbc.sql("""
                SELECT id FROM quiz_question_category WHERE course_id = :course
                 ORDER BY (name = :general) DESC, position, name, id LIMIT 1""")
                .param("course", courseId).param("general", GENERAL).query(UUID.class).optional();
    }

    @Transactional(readOnly = true)
    boolean categoryNameTaken(UUID courseId, String name, UUID except) {
        return jdbc.sql("SELECT count(*) FROM quiz_question_category WHERE course_id = :course AND name = :name AND id <> :except")
                .param("course", courseId).param("name", name).param("except", except == null ? new UUID(0, 0) : except)
                .query(Integer.class).single() > 0;
    }

    @Transactional
    void insertCategory(UUID id, UUID courseId, String name) {
        jdbc.sql("""
                INSERT INTO quiz_question_category (id, tenant_id, course_id, name, position)
                VALUES (:id, :tenant, :course, :name,
                        (SELECT coalesce(max(position) + 1, 0) FROM quiz_question_category WHERE course_id = :course))""")
                .param("id", id).param("tenant", TenantContext.require()).param("course", courseId).param("name", name).update();
    }

    /** La categoría del curso con ese nombre exacto (la importación reutiliza la que ya existe). */
    @Transactional(readOnly = true)
    public Optional<UUID> categoryByName(UUID courseId, String name) {
        return jdbc.sql("SELECT id FROM quiz_question_category WHERE course_id = :course AND name = :name")
                .param("course", courseId).param("name", name).query(UUID.class).optional();
    }

    /** Crea la categoría al final si el curso no tiene otra con ese nombre; concurrente sin duplicar. Devuelve si la creó. */
    @Transactional
    public boolean insertCategoryIfAbsent(UUID id, UUID courseId, String name) {
        return jdbc.sql("""
                INSERT INTO quiz_question_category (id, tenant_id, course_id, name, position)
                VALUES (:id, :tenant, :course, :name,
                        (SELECT coalesce(max(position) + 1, 0) FROM quiz_question_category WHERE course_id = :course))
                ON CONFLICT (course_id, name) DO NOTHING""")
                .param("id", id).param("tenant", TenantContext.require()).param("course", courseId).param("name", name).update() == 1;
    }

    @Transactional
    void updateCategory(UUID id, String name, int position) {
        jdbc.sql("UPDATE quiz_question_category SET name = :name, position = :position WHERE id = :id")
                .param("name", name).param("position", position).param("id", id).update();
    }

    /**
     * Bloquea la categoría hasta el fin de la transacción antes de decidir si se borra: una pregunta nueva en ella (FK, que toma
     * {@code FOR KEY SHARE}) espera, así el recuento no queda viejo.
     */
    @Transactional
    void lockCategory(UUID categoryId) {
        jdbc.sql("SELECT 1 FROM quiz_question_category WHERE id = :id FOR UPDATE").param("id", categoryId).query(Integer.class).list();
    }

    /** Preguntas de la categoría que impiden borrarla: las activas y las archivadas que aún usa algún cuestionario. */
    @Transactional(readOnly = true)
    int blockingQuestions(UUID categoryId) {
        return jdbc.sql("SELECT count(*) FROM quiz_question q WHERE q.category_id = :category AND (q.archived_at IS NULL OR " + USED + ")")
                .param("category", categoryId).query(Integer.class).single();
    }

    /** ¿Alguna casilla «al azar de» esta categoría? */
    @Transactional(readOnly = true)
    boolean categoryInRandomSlots(UUID categoryId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM quiz_slot WHERE random_category_id = :category)")
                .param("category", categoryId).query(Boolean.class).single();
    }

    /** Borra la categoría y sus preguntas archivadas (quien llama comprobó que ninguna está en uso); devuelve sus imágenes. */
    @Transactional
    List<UUID> deleteCategory(UUID categoryId) {
        List<UUID> images = jdbc.sql("SELECT images FROM quiz_question WHERE category_id = :category")
                .param("category", categoryId).query((rs, n) -> uuids(rs.getString("images"))).list()
                .stream().flatMap(List::stream).toList();
        jdbc.sql("DELETE FROM quiz_question WHERE category_id = :category").param("category", categoryId).update();
        jdbc.sql("DELETE FROM quiz_question_category WHERE id = :category").param("category", categoryId).update();
        return images;
    }

    // ------------------------------------------------------------------ preguntas

    @Transactional
    public void insertQuestion(Question q, UUID createdBy) {
        jdbc.sql("""
                INSERT INTO quiz_question (id, tenant_id, course_id, category_id, type, name, text_md, images, default_points,
                                           general_feedback_md, data, version, origin, created_by)
                VALUES (:id, :tenant, :course, :category, :type, :name, :text, CAST(:images AS jsonb), :points, :feedback,
                        CAST(:data AS jsonb), :version, :origin, :createdBy)""")
                .param("id", q.id()).param("tenant", TenantContext.require()).param("course", q.courseId())
                .param("category", q.categoryId()).param("type", q.type().name()).param("name", q.name()).param("text", q.textMd())
                .param("images", json.writeValueAsString(q.images())).param("points", q.defaultPoints())
                .param("feedback", q.generalFeedbackMd()).param("data", json.writeValueAsString(q.data()))
                .param("version", q.version()).param("origin", q.origin()).param("createdBy", createdBy).update();
    }

    /** Reemplaza el contenido y sube la versión. */
    @Transactional
    void updateQuestion(Question q) {
        jdbc.sql("""
                UPDATE quiz_question SET category_id = :category, name = :name, text_md = :text, images = CAST(:images AS jsonb),
                       default_points = :points, general_feedback_md = :feedback, data = CAST(:data AS jsonb),
                       version = version + 1, updated_at = now()
                 WHERE id = :id""")
                .param("category", q.categoryId()).param("name", q.name()).param("text", q.textMd())
                .param("images", json.writeValueAsString(q.images())).param("points", q.defaultPoints())
                .param("feedback", q.generalFeedbackMd()).param("data", json.writeValueAsString(q.data())).param("id", q.id()).update();
    }

    @Transactional(readOnly = true)
    Optional<Question> question(UUID id) {
        return jdbc.sql(SELECT_QUESTION + " WHERE id = :id").param("id", id).query(this::mapQuestion).optional();
    }

    /** Como {@link #question} y bloquea la fila hasta el fin de la transacción (ediciones y borrados simultáneos). */
    @Transactional
    Optional<Question> questionForUpdate(UUID id) {
        return jdbc.sql(SELECT_QUESTION + " WHERE id = :id FOR UPDATE").param("id", id).query(this::mapQuestion).optional();
    }

    /** Preguntas activas del curso entre {@code ids} y las de las categorías {@code categoryIds}, sin repetir, en orden de nombre. */
    @Transactional(readOnly = true)
    List<Question> activeQuestions(UUID courseId, Collection<UUID> ids, Collection<UUID> categoryIds) {
        return jdbc.sql(SELECT_QUESTION
                + " WHERE course_id = :course AND archived_at IS NULL AND (id IN (:ids) OR category_id IN (:categories))"
                + " ORDER BY lower(name), id")
                .param("course", courseId).param("ids", nonEmpty(ids)).param("categories", nonEmpty(categoryIds))
                .query(this::mapQuestion).list();
    }

    /**
     * Una página de preguntas activas del curso, por nombre (sin mayúsculas) e id, después de la posición {@code (afterKey, afterId)}
     * si se da. Filtros opcionales: categoría, tipo y texto (en el nombre o el enunciado, sin mayúsculas).
     */
    @Transactional(readOnly = true)
    List<Listed> page(UUID courseId, UUID categoryId, QuestionType type, String text, String afterKey, UUID afterId, int limit) {
        StringBuilder sql = new StringBuilder(SELECT_QUESTION).append(" WHERE course_id = :course AND archived_at IS NULL");
        if (categoryId != null) sql.append(" AND category_id = :category");
        if (type != null) sql.append(" AND type = :type");
        if (text != null) sql.append(" AND (name ILIKE :text ESCAPE '\\' OR text_md ILIKE :text ESCAPE '\\')");
        if (afterKey != null) sql.append(" AND (lower(name), id) > (:afterKey, :afterId)");
        sql.append(" ORDER BY lower(name), id LIMIT :limit");
        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString()).param("course", courseId).param("limit", limit);
        if (categoryId != null) spec = spec.param("category", categoryId);
        if (type != null) spec = spec.param("type", type.name());
        if (text != null) spec = spec.param("text", "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        if (afterKey != null) spec = spec.param("afterKey", afterKey).param("afterId", afterId);
        return spec.query((rs, n) -> new Listed(mapQuestion(rs, n), rs.getString("sort_key"))).list();
    }

    /** ¿La usa alguna casilla o la foto de algún intento? */
    @Transactional(readOnly = true)
    boolean inUse(UUID questionId) {
        return jdbc.sql("SELECT " + USED + " FROM (SELECT CAST(:id AS uuid) AS id) q").param("id", questionId)
                .query(Boolean.class).single();
    }

    @Transactional
    void archive(UUID questionId) {
        jdbc.sql("UPDATE quiz_question SET archived_at = now(), updated_at = now() WHERE id = :id AND archived_at IS NULL")
                .param("id", questionId).update();
    }

    @Transactional
    void deleteQuestion(UUID questionId) {
        jdbc.sql("DELETE FROM quiz_question WHERE id = :id").param("id", questionId).update();
    }

    /**
     * Cuestionarios que usan la pregunta y ya tienen algún intento real (no de vista previa): por una casilla fija o porque la
     * pregunta salió en uno de sus intentos (casillas al azar). Por título.
     */
    @Transactional(readOnly = true)
    List<QuizRef> quizzesWithAttempts(UUID questionId) {
        return jdbc.sql("""
                SELECT i.id, i.title FROM course_item i
                 WHERE EXISTS (SELECT 1 FROM quiz_attempt a WHERE a.item_id = i.id AND NOT a.preview)
                   AND (EXISTS (SELECT 1 FROM quiz_slot s WHERE s.item_id = i.id AND s.question_id = :question)
                        OR EXISTS (SELECT 1 FROM quiz_attempt a JOIN quiz_attempt_question aq ON aq.attempt_id = a.id
                                    WHERE a.item_id = i.id AND NOT a.preview AND aq.question_id = :question))
                 ORDER BY i.title, i.id""")
                .param("question", questionId).query((rs, n) -> new QuizRef(rs.getObject("id", UUID.class), rs.getString("title")))
                .list();
    }

    /**
     * ¿Sigue alguna pregunta (de cualquier curso de la institución) o alguna foto de intento usando la imagen? La foto de un intento
     * guarda sus imágenes en {@code snapshot.images} (lista de ids, como {@code quiz_question.images}).
     */
    @Transactional(readOnly = true)
    boolean imageReferenced(UUID assetId) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM quiz_question WHERE images @> jsonb_build_array(CAST(:asset AS text)))
                    OR EXISTS (SELECT 1 FROM quiz_attempt_question WHERE snapshot -> 'images' @> jsonb_build_array(CAST(:asset AS text)))""")
                .param("asset", assetId.toString()).query(Boolean.class).single();
    }

    /**
     * De {@code assetIds}, las que usa alguna pregunta o alguna foto de intento: la misma regla que {@link #imageReferenced}, para muchas
     * imágenes en una consulta (el barrido diario de imágenes huérfanas).
     */
    @Transactional(readOnly = true)
    Set<UUID> referencedImages(Collection<UUID> assetIds) {
        if (assetIds.isEmpty()) return Set.of();
        return new HashSet<>(jdbc.sql("""
                SELECT DISTINCT CAST(img AS uuid) FROM (
                    SELECT jsonb_array_elements_text(images) AS img FROM quiz_question WHERE jsonb_typeof(images) = 'array'
                    UNION ALL
                    SELECT jsonb_array_elements_text(snapshot -> 'images') FROM quiz_attempt_question
                     WHERE jsonb_typeof(snapshot -> 'images') = 'array') r
                 WHERE img = ANY(CAST(:ids AS text[]))""")
                .param("ids", assetIds.stream().map(UUID::toString).toArray(String[]::new)).query(UUID.class).list());
    }

    // ------------------------------------------------------------------ cursos

    /** Los demás cursos de la institución, por nombre (quien llama filtra por permiso). */
    @Transactional(readOnly = true)
    List<CourseRef> otherCourses(UUID courseId) {
        return jdbc.sql("SELECT id, node_id, short_name, full_name FROM course WHERE id <> :course ORDER BY full_name, short_name, id")
                .param("course", courseId)
                .query((rs, n) -> new CourseRef(rs.getObject("id", UUID.class), rs.getLong("node_id"), rs.getString("short_name"),
                        rs.getString("full_name")))
                .list();
    }

    // ------------------------------------------------------------------ mapeo

    private static Category category(ResultSet rs, int n) throws SQLException {
        return new Category(rs.getObject("id", UUID.class), rs.getObject("course_id", UUID.class), rs.getString("name"),
                rs.getInt("position"), rs.getInt("n"));
    }

    private Question mapQuestion(ResultSet rs, int n) throws SQLException {
        return new Question(rs.getObject("id", UUID.class), rs.getObject("course_id", UUID.class), rs.getObject("category_id", UUID.class),
                QuestionType.valueOf(rs.getString("type")), rs.getString("name"), rs.getString("text_md"), uuids(rs.getString("images")),
                rs.getBigDecimal("default_points"), rs.getString("general_feedback_md"),
                json.readValue(rs.getString("data"), QuestionData.class), rs.getInt("version"), instant(rs, "archived_at"),
                rs.getString("origin"), instant(rs, "created_at"), instant(rs, "updated_at"));
    }

    private List<UUID> uuids(String raw) {
        return json.readValue(raw, new TypeReference<List<UUID>>() { });
    }

    /** {@code IN ()} no es SQL válido: una lista vacía se sustituye por un id que no existe. */
    private static Collection<UUID> nonEmpty(Collection<UUID> ids) {
        return ids == null || ids.isEmpty() ? List.of(new UUID(0, 0)) : ids;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime v = rs.getObject(column, OffsetDateTime.class);
        return v == null ? null : v.toInstant();
    }
}
