package cloud.aulasvirtuales.lms.forum;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** V18: tablas del foro con RLS forzada, CHECK de forma, únicos, búsqueda en español, cascadas y backfill por arquetipo. */
class V18MigrationTest extends AbstractIntegrationTest {

    static final List<String> TABLES = List.of("forum_space", "forum_topic", "forum_post", "forum_reaction", "forum_read",
            "forum_report", "forum_attachment");

    @Autowired Environment env;

    SingleConnectionDataSource ds;
    JdbcTemplate j;
    UUID tenant;
    UUID user;
    UUID course;
    UUID space;
    UUID topic;
    UUID root;

    @BeforeEach
    void seed() {
        // Una sola conexión con app.tenant_id fijado. OJO: el usuario de Flyway de Testcontainers es superusuario y se salta la RLS
        // aunque esté forzada, así que ve las filas que dejan otras pruebas en la base compartida: todo conteo filtra por `tenant`.
        ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"), true);
        j = new JdbcTemplate(ds);
        tenant = UUID.randomUUID();
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, 'V18', 'ACTIVE')", tenant, "v18" + tenant.toString().substring(0, 8));
        j.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, tenant.toString());
        user = newUser("ana");
        course = UUID.randomUUID();
        Long node = j.queryForObject("INSERT INTO scope_node(tenant_id, level, path) VALUES (?, 10, 'c'::ltree) RETURNING id", Long.class, tenant);
        j.update("INSERT INTO course(id, tenant_id, node_id, short_name, full_name) VALUES (?, ?, ?, 'C1', 'Curso 1')", course, tenant, node);
        space = UUID.randomUUID();
        j.update("INSERT INTO forum_space(id, tenant_id, course_id, kind) VALUES (?, ?, ?, 'WALL')", space, tenant, course);
        topic = newTopic("GENERAL", "Hola", user);
        root = newPost(topic, null, 0, "Cuerpo", user);
    }

    @AfterEach
    void cleanUp() {
        j.update("DELETE FROM tenant WHERE id = ?", tenant);  // arrastra todo por ON DELETE CASCADE
        ds.destroy();
    }

    private UUID newUser(String name) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO app_user(id, tenant_id, username, email, status, display_name) VALUES (?, ?, ?, ?, 'ACTIVE', ?)",
                id, tenant, name, name + "@v18.test", name);
        return id;
    }

    private UUID newTopic(String category, String title, UUID author) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO forum_topic(id, tenant_id, space_id, category, author_id, title, last_activity_by) VALUES (?, ?, ?, ?, ?, ?, ?)",
                id, tenant, space, category, author, title, author);
        return id;
    }

    private UUID newPost(UUID topicId, UUID parent, int depth, String body, UUID author) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO forum_post(id, tenant_id, topic_id, parent_id, depth, author_id, body) VALUES (?, ?, ?, ?, ?, ?, ?)",
                id, tenant, topicId, parent, depth, author, body);
        return id;
    }

    /** Filas de la institución de la prueba (no de toda la base: ver la nota de la conexión en {@link #seed()}). */
    private void count(String table, int expected) {
        assertThat(j.queryForObject("SELECT count(*) FROM " + table + " WHERE tenant_id = ?", Integer.class, tenant)).as(table).isEqualTo(expected);
    }

    @Test
    void createsSevenTablesWithForcedRls() {
        for (String table : TABLES) {
            Map<String, Object> rel = j.queryForMap(
                    "SELECT relrowsecurity, relforcerowsecurity FROM pg_class WHERE oid = ('public.' || ?)::regclass", table);
            assertThat(rel.get("relrowsecurity")).as(table).isEqualTo(true);
            assertThat(rel.get("relforcerowsecurity")).as(table).isEqualTo(true);
        }
    }

    @Test
    void postParentIndexExists() {
        assertThat(j.queryForObject("SELECT indexdef FROM pg_indexes WHERE indexname = 'forum_post_parent_idx'", String.class))
                .contains("forum_post").contains("(parent_id)");
    }

    @Test
    void postDepthRejectsThree() {
        UUID reply = newPost(topic, root, 1, "Respuesta", user);
        newPost(topic, reply, 2, "Respuesta a respuesta", user);
        assertThatThrownBy(() -> newPost(topic, reply, 3, "Demasiado profunda", user)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> newPost(topic, root, 0, "Raíz con padre", user)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> newPost(topic, null, 1, "Respuesta sin padre", user)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void topicCategoryRejectsUnknown() {
        for (String ok : List.of("ANNOUNCEMENTS", "QUESTIONS", "INTRODUCTIONS", "GENERAL")) newTopic(ok, "T " + ok, user);
        assertThatThrownBy(() -> newTopic("MISC", "x", user)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> newTopic("RESOURCES", "x", user)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> newTopic("GENERAL", "", user)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> newTopic("GENERAL", "x".repeat(201), user)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void postBodyLengthIsBounded() {
        assertThatThrownBy(() -> newPost(topic, root, 1, "", user)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> newPost(topic, root, 1, "x".repeat(10001), user)).isInstanceOf(DataIntegrityViolationException.class);
        newPost(topic, root, 1, "x".repeat(10000), user);
    }

    private void reaction(String kind, UUID userId) {
        j.update("INSERT INTO forum_reaction(post_id, user_id, kind, tenant_id) VALUES (?, ?, ?, ?)", root, userId, kind, tenant);
    }

    @Test
    void reactionKindRejectsUnknown() {
        reaction("LIKE", user);
        reaction("HELPED", newUser("bruno"));
        reaction("CELEBRATE", newUser("carla"));
        assertThatThrownBy(() -> reaction("LOVE", newUser("diego"))).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> reaction("LIKE", user)).isInstanceOf(DataIntegrityViolationException.class);  // PK (post, user)
    }

    private void report(UUID reporter, String reason, String resolution) {
        j.update("INSERT INTO forum_report(id, tenant_id, post_id, reporter_id, reason, resolution) VALUES (?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), tenant, root, reporter, reason, resolution);
    }

    @Test
    void reportIsUniquePerReporter() {
        report(user, "spam", null);
        assertThatThrownBy(() -> report(user, "otra vez", null)).isInstanceOf(DataIntegrityViolationException.class);
        UUID other = newUser("bruno");
        report(other, "spam", "DISMISSED");
        assertThatThrownBy(() -> report(newUser("carla"), "x".repeat(501), null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> report(newUser("diego"), "ok", "IGNORED")).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void spaceIsUniquePerCourse() {
        assertThatThrownBy(() -> j.update("INSERT INTO forum_space(id, tenant_id, course_id, kind) VALUES (?, ?, ?, 'WALL')",
                UUID.randomUUID(), tenant, course)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> j.update("UPDATE forum_space SET kind = 'OTHER' WHERE id = ?", space))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void bodySearchMatchesSpanishStemming() {
        newPost(topic, root, 1, "Corriendo ejercicios", user);
        assertThat(j.queryForObject("SELECT count(*) FROM forum_post WHERE tenant_id = ? AND body_search @@ plainto_tsquery('spanish', 'ejercicio')",
                Integer.class, tenant))
                .isEqualTo(1);
        UUID t2 = newTopic("QUESTIONS", "Preguntas frecuentes", user);
        assertThat(j.queryForObject("SELECT count(*) FROM forum_topic WHERE id = ? AND title_search @@ plainto_tsquery('spanish', 'pregunta')",
                Integer.class, t2)).isEqualTo(1);
    }

    @Test
    void deletingCourseCascadesEverything() {
        UUID reply = newPost(topic, root, 1, "Respuesta", user);
        reaction("LIKE", user);
        report(user, "spam", null);
        j.update("INSERT INTO forum_read(topic_id, user_id, tenant_id) VALUES (?, ?, ?)", topic, user, tenant);
        UUID asset = UUID.randomUUID();
        j.update("INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, owner_user_id, purpose) "
                + "VALUES (?, ?, ?, 'text/plain', 1, 'a.txt', 'PRIVATE', 'READY', ?, 'FORUM_ATTACHMENT')", asset, tenant, "k/" + asset, user);
        j.update("INSERT INTO forum_attachment(post_id, asset_id, tenant_id) VALUES (?, ?, ?)", reply, asset, tenant);
        j.update("DELETE FROM course WHERE id = ?", course);
        for (String table : TABLES) count(table, 0);
    }

    @Test
    void deletingAuthorKeepsPostWithNullAuthor() {
        UUID author = newUser("autor");
        UUID t2 = newTopic("GENERAL", "De autor", author);
        UUID p2 = newPost(t2, null, 0, "Texto", author);
        j.update("DELETE FROM app_user WHERE id = ?", author);
        assertThat(j.queryForObject("SELECT count(*) FROM forum_post WHERE id = ? AND author_id IS NULL", Integer.class, p2)).isEqualTo(1);
        assertThat(j.queryForObject("SELECT count(*) FROM forum_topic WHERE id = ? AND author_id IS NULL AND last_activity_by IS NULL",
                Integer.class, t2)).isEqualTo(1);
    }

    @Test
    void assetPurposeAcceptsForumAttachment() {
        UUID asset = UUID.randomUUID();
        j.update("INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, owner_user_id, purpose) "
                + "VALUES (?, ?, ?, 'image/png', 1, 'a.png', 'PRIVATE', 'READY', ?, 'FORUM_ATTACHMENT')", asset, tenant, "k/" + asset, user);
        assertThat(j.queryForObject("SELECT count(*) FROM asset WHERE tenant_id = ? AND purpose = 'FORUM_ATTACHMENT'", Integer.class, tenant)).isEqualTo(1);
    }

    @Test
    void openReportsHaveTheirPartialIndex() {
        assertThat(j.queryForList("SELECT indexdef FROM pg_indexes WHERE tablename = 'forum_report'", String.class))
                .anyMatch(d -> d.contains("(tenant_id)") && d.contains("WHERE (resolved_at IS NULL)"));
    }

    // ------------------------------------------------------------------ backfill por arquetipo

    private UUID tenantWithRoles(String slug, String... archetypes) {
        UUID t = UUID.randomUUID();
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, ?, 'ACTIVE')", t, slug + t.toString().substring(0, 6), slug);
        j.update("INSERT INTO scope_node(tenant_id, level, path) VALUES (?, 10, ?::ltree)", t, slug);
        int i = 0;
        for (String a : archetypes) {
            j.update("INSERT INTO role(id, tenant_id, code, name, archetype, sort_order) VALUES (?, ?, ?, ?, ?, ?)",
                    UUID.randomUUID(), t, a.toLowerCase(), a, a, i++);
        }
        return t;
    }

    private List<String> caps(UUID t, String archetype) {
        return j.queryForList("""
                SELECT rc.capability_code FROM role_capability rc JOIN role r ON r.id = rc.role_id
                WHERE rc.tenant_id = ? AND r.archetype = ? AND rc.capability_code LIKE 'forum:%' AND rc.permission = 1""", String.class, t, archetype);
    }

    @Test
    void backfillGrantsCapabilitiesByArchetypeOnlyWithinTenant() throws Exception {
        UUID a = tenantWithRoles("bf-a", "MANAGER", "EDITING_TEACHER", "TEACHER", "STUDENT", "AUTHENTICATED");
        UUID b = tenantWithRoles("bf-b", "STUDENT");
        try {
            String block;
            try (var in = V18MigrationTest.class.getResourceAsStream("/db/migration/V18__forum.sql")) {
                String all = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                int start = all.indexOf("DO $$");
                block = all.substring(start, all.indexOf("$$;", start + 5) + 3);
            }
            j.execute(block);
            j.execute(block);  // repetible
            assertThat(caps(a, "STUDENT")).containsExactlyInAnyOrder("forum:view", "forum:post");
            assertThat(caps(a, "TEACHER")).containsExactlyInAnyOrder("forum:view", "forum:post", "forum:announce", "forum:moderate");
            assertThat(caps(a, "EDITING_TEACHER")).containsExactlyInAnyOrder("forum:view", "forum:post", "forum:announce", "forum:moderate");
            assertThat(caps(a, "MANAGER")).containsExactlyInAnyOrder("forum:view", "forum:post", "forum:announce", "forum:moderate", "forum:reopen");
            assertThat(caps(a, "AUTHENTICATED")).isEmpty();
            assertThat(caps(b, "STUDENT")).containsExactlyInAnyOrder("forum:view", "forum:post");
            assertThat(j.queryForObject("""
                    SELECT count(*) FROM role_capability rc JOIN role r ON r.id = rc.role_id WHERE r.tenant_id <> rc.tenant_id""",
                    Integer.class)).isZero();
            assertThat(j.queryForObject("""
                    SELECT count(*) FROM role_capability rc JOIN scope_node n ON n.id = rc.node_id WHERE n.tenant_id <> rc.tenant_id""",
                    Integer.class)).isZero();
        } finally {
            j.update("DELETE FROM tenant WHERE id IN (?, ?)", a, b);
        }
    }

    @Test
    void capabilitiesAreRegistered() {
        assertThat(j.queryForList("SELECT code FROM capability WHERE code LIKE 'forum:%'", String.class))
                .containsExactlyInAnyOrder("forum:view", "forum:post", "forum:announce", "forum:moderate", "forum:reopen");
    }
}
