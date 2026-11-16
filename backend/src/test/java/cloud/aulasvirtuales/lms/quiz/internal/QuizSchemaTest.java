package cloud.aulasvirtuales.lms.quiz.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** V56: ítems QUIZ, propósito QUIZ_IMAGE y las ocho tablas del cuestionario con RLS forzada y las reglas de forma del esquema. */
class QuizSchemaTest extends AbstractIntegrationTest {

    @Autowired Environment env;

    SingleConnectionDataSource ds;
    JdbcTemplate j;
    UUID tenant;
    UUID user;
    UUID course;
    UUID section;
    UUID category;
    int nextPosition = 0;

    @BeforeEach
    void seed() {
        ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"), true);
        j = new JdbcTemplate(ds);
        tenant = UUID.randomUUID();
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, 'V56', 'ACTIVE')", tenant, "v56" + tenant.toString().substring(0, 8));
        j.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, tenant.toString());
        user = UUID.randomUUID();
        j.update("INSERT INTO app_user(id, tenant_id, username, email, status, display_name) VALUES (?, ?, 'ana', 'ana@v56.test', 'ACTIVE', 'ana')",
                user, tenant);
        course = UUID.randomUUID();
        Long node = j.queryForObject("INSERT INTO scope_node(tenant_id, level, path) VALUES (?, 10, 'c'::ltree) RETURNING id", Long.class, tenant);
        j.update("INSERT INTO course(id, tenant_id, node_id, short_name, full_name) VALUES (?, ?, ?, 'C1', 'Curso 1')", course, tenant, node);
        section = UUID.randomUUID();
        j.update("INSERT INTO course_section(id, tenant_id, course_id, title, position) VALUES (?, ?, ?, 'S1', 0)", section, tenant, course);
        category = UUID.randomUUID();
        j.update("INSERT INTO quiz_question_category(id, tenant_id, course_id, name) VALUES (?, ?, ?, 'General')", category, tenant, course);
    }

    @AfterEach
    void cleanUp() {
        j.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, tenant.toString());
        j.update("DELETE FROM asset WHERE tenant_id = ?", tenant);
        j.update("DELETE FROM tenant WHERE id = ?", tenant);
        ds.destroy();
    }

    private UUID item(String kind) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position) VALUES (?, ?, ?, ?, ?, 'Cuestionario', ?)",
                id, tenant, course, section, kind, nextPosition++);
        return id;
    }

    private UUID quiz() {
        UUID id = item("QUIZ");
        j.update("INSERT INTO quiz_activity(item_id, tenant_id) VALUES (?, ?)", id, tenant);
        return id;
    }

    private UUID question() {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO quiz_question(id, tenant_id, course_id, category_id, type, name, text_md) VALUES (?, ?, ?, ?, 'ESSAY', 'P', 'Enunciado')",
                id, tenant, course, category);
        return id;
    }

    private UUID attempt(UUID item, int number, String state, boolean preview) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO quiz_attempt(id, tenant_id, item_id, course_id, user_id, number, state, preview, started_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, now())",
                id, tenant, item, course, user, number, state, preview);
        return id;
    }

    @Test
    void theNewTablesHaveForcedRls() {
        List<String> forced = j.queryForList("""
                SELECT relname FROM pg_class WHERE relname IN ('quiz_question_category', 'quiz_question', 'quiz_import', 'quiz_activity', 'quiz_slot',
                  'quiz_override', 'quiz_attempt', 'quiz_attempt_question', 'quiz_grade_history')
                  AND relkind = 'r' AND relrowsecurity AND relforcerowsecurity ORDER BY 1""", String.class);
        assertThat(forced).containsExactly("quiz_activity", "quiz_attempt", "quiz_attempt_question", "quiz_grade_history", "quiz_import",
                "quiz_override", "quiz_question", "quiz_question_category", "quiz_slot");
    }

    @Test
    void courseItemAcceptsQuiz() {
        assertThat(item("QUIZ")).isNotNull();
        assertThatThrownBy(() -> j.update(
                "INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, page_html, page_doc) VALUES (?, ?, ?, ?, 'QUIZ', 'T', ?, '<p>x</p>', '{}'::jsonb)",
                UUID.randomUUID(), tenant, course, section, nextPosition++)).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("course_item_kind_ck");
        assertThat(item("ASSIGNMENT")).isNotNull();
        assertThatThrownBy(() -> item("OTHER")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void assetPurposeAcceptsQuizImage() {
        String sql = "INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, owner_user_id, purpose) "
                + "VALUES (?, ?, ?, 'image/png', 1, 'a.png', 'PRIVATE', 'READY', ?, ?)";
        assertThat(j.update(sql, UUID.randomUUID(), tenant, "k/" + UUID.randomUUID(), user, "QUIZ_IMAGE")).isEqualTo(1);
        assertThat(j.update(sql, UUID.randomUUID(), tenant, "k/" + UUID.randomUUID(), user, "CERTIFICATE")).isEqualTo(1);
        assertThatThrownBy(() -> j.update(sql, UUID.randomUUID(), tenant, "k/" + UUID.randomUUID(), user, "OTRO"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void slotHasExactlyOneSource() {
        UUID quiz = quiz();
        UUID q = question();
        String sql = "INSERT INTO quiz_slot(id, tenant_id, item_id, position, page, question_id, random_category_id, points) VALUES (?, ?, ?, ?, 1, ?, ?, 1)";
        assertThatThrownBy(() -> j.update(sql, UUID.randomUUID(), tenant, quiz, 0, null, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> j.update(sql, UUID.randomUUID(), tenant, quiz, 0, q, category)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(j.update(sql, UUID.randomUUID(), tenant, quiz, 0, q, null)).isEqualTo(1);
        assertThat(j.update(sql, UUID.randomUUID(), tenant, quiz, 1, null, category)).isEqualTo(1);
    }

    @Test
    void aQuestionInUseCannotBeDeleted() {
        UUID quiz = quiz();
        UUID q = question();
        j.update("INSERT INTO quiz_slot(id, tenant_id, item_id, position, question_id, points) VALUES (?, ?, ?, 0, ?, 1)", UUID.randomUUID(), tenant, quiz, q);
        assertThatThrownBy(() -> j.update("DELETE FROM quiz_question WHERE id = ?", q)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void onlyOneAttemptInProgressPerPerson() {
        UUID quiz = quiz();
        attempt(quiz, 1, "IN_PROGRESS", false);
        assertThatThrownBy(() -> attempt(quiz, 2, "IN_PROGRESS", false)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> attempt(quiz, 2, "IN_PROGRESS", true)).isInstanceOf(DataIntegrityViolationException.class);
        UUID other = quiz();
        assertThat(attempt(other, 1, "IN_PROGRESS", false)).isNotNull();   // otro cuestionario no interfiere
    }

    @Test
    void attemptNumbersAreUniqueExceptForPreviews() {
        UUID quiz = quiz();
        attempt(quiz, 1, "GRADED", false);
        assertThatThrownBy(() -> attempt(quiz, 1, "GRADED", false)).isInstanceOf(DataIntegrityViolationException.class);
        attempt(quiz, 1, "GRADED", true);
        attempt(quiz, 1, "GRADED", true);
        assertThatThrownBy(() -> attempt(quiz, 2, "OTHER", false)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void activityRules() {
        UUID ok = item("QUIZ");
        j.update("INSERT INTO quiz_activity(item_id, tenant_id, open_at, close_at) VALUES (?, ?, '2030-01-01T00:00:00Z', '2030-01-02T00:00:00Z')", ok, tenant);
        assertThat(j.queryForObject("SELECT grade_method || max_points || paging FROM quiz_activity WHERE item_id = ?", String.class, ok)).isEqualTo("HIGHEST10.00ALL");
        UUID bad = item("QUIZ");
        for (String cols : new String[] {"open_at, close_at) VALUES (?, ?, '2030-01-02T00:00:00Z', '2030-01-02T00:00:00Z')",
                "time_limit_minutes) VALUES (?, ?, 601)", "max_attempts) VALUES (?, ?, 11)", "max_points) VALUES (?, ?, 0)",
                "grade_method) VALUES (?, ?, 'MEDIAN')", "paging) VALUES (?, ?, 'NONE')"}) {
            assertThatThrownBy(() -> j.update("INSERT INTO quiz_activity(item_id, tenant_id, " + cols, bad, tenant))
                    .as(cols).isInstanceOf(DataIntegrityViolationException.class);
        }
    }

    @Test
    void overrideIsUniquePerPerson() {
        UUID quiz = quiz();
        String sql = "INSERT INTO quiz_override(id, tenant_id, item_id, user_id, max_attempts) VALUES (?, ?, ?, ?, 3)";
        assertThat(j.update(sql, UUID.randomUUID(), tenant, quiz, user)).isEqualTo(1);
        assertThatThrownBy(() -> j.update(sql, UUID.randomUUID(), tenant, quiz, user)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void categoryNameIsUniquePerCourse() {
        assertThatThrownBy(() -> j.update("INSERT INTO quiz_question_category(id, tenant_id, course_id, name) VALUES (?, ?, ?, 'General')",
                UUID.randomUUID(), tenant, course)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void deletingTheItemRemovesTheQuizAndItsAttempts() {
        UUID quiz = quiz();
        UUID q = question();
        UUID attempt = attempt(quiz, 1, "GRADED", false);
        UUID aq = UUID.randomUUID();
        j.update("INSERT INTO quiz_attempt_question(id, tenant_id, attempt_id, position, question_id, question_version, snapshot, points_max) "
                + "VALUES (?, ?, ?, 0, ?, 1, '{}'::jsonb, 1)", aq, tenant, attempt, q);
        j.update("INSERT INTO quiz_grade_history(id, tenant_id, attempt_question_id, attempt_id, after, source) VALUES (?, ?, ?, ?, '{}'::jsonb, 'MANUAL')",
                UUID.randomUUID(), tenant, aq, attempt);
        assertThatThrownBy(() -> j.update("UPDATE quiz_grade_history SET source = 'OTHER'")).isInstanceOf(DataIntegrityViolationException.class);
        j.update("DELETE FROM course_item WHERE id = ?", quiz);
        // por institución: esta conexión no pasa por la RLS y ve las filas que dejan otras pruebas
        for (String t : new String[] {"quiz_activity", "quiz_attempt", "quiz_attempt_question", "quiz_grade_history"}) {
            assertThat(j.queryForObject("SELECT count(*) FROM " + t + " WHERE tenant_id = ?", Integer.class, tenant)).as(t).isZero();
        }
        assertThat(j.queryForObject("SELECT count(*) FROM quiz_question WHERE tenant_id = ?", Integer.class, tenant)).isEqualTo(1);
    }

    /**
     * V59: los índices de V56 sobre (item_id, user_id) son parciales (solo no-vista-previa, solo en curso); las consultas que piden todos
     * los intentos de una persona en un cuestionario —y el borrado en cascada desde quiz_activity— necesitan uno sin predicado.
     */
    @Test
    void attemptsOfAPersonInAQuizHaveAnIndexWithoutPredicate() {
        List<String> definitions = j.queryForList("SELECT indexdef FROM pg_indexes WHERE schemaname = current_schema() AND tablename = 'quiz_attempt'",
                String.class);
        assertThat(definitions).anyMatch(d -> d.contains("(item_id, user_id)") && !d.contains(" WHERE "));
    }
}
