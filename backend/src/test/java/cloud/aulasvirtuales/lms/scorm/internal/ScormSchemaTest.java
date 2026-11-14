package cloud.aulasvirtuales.lms.scorm.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.material.ItemBlock;
import cloud.aulasvirtuales.lms.material.ItemKind;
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

/** V57: ítems SCORM, propósito SCORM_PACKAGE y las cinco tablas de SCORM con RLS forzada y las reglas de forma del esquema. */
class ScormSchemaTest extends AbstractIntegrationTest {

    @Autowired Environment env;

    SingleConnectionDataSource ds;
    JdbcTemplate j;
    UUID tenant;
    UUID user;
    UUID course;
    UUID section;
    int nextPosition = 0;

    @BeforeEach
    void seed() {
        ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"), true);
        j = new JdbcTemplate(ds);
        tenant = UUID.randomUUID();
        j.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, 'V57', 'ACTIVE')", tenant, "v57" + tenant.toString().substring(0, 8));
        j.queryForObject("SELECT set_config('app.tenant_id', ?, false)", String.class, tenant.toString());
        user = UUID.randomUUID();
        j.update("INSERT INTO app_user(id, tenant_id, username, email, status, display_name) VALUES (?, ?, 'ana', 'ana@v57.test', 'ACTIVE', 'ana')",
                user, tenant);
        course = UUID.randomUUID();
        Long node = j.queryForObject("INSERT INTO scope_node(tenant_id, level, path) VALUES (?, 10, 'c'::ltree) RETURNING id", Long.class, tenant);
        j.update("INSERT INTO course(id, tenant_id, node_id, short_name, full_name) VALUES (?, ?, ?, 'C1', 'Curso 1')", course, tenant, node);
        section = UUID.randomUUID();
        j.update("INSERT INTO course_section(id, tenant_id, course_id, title, position) VALUES (?, ?, ?, 'S1', 0)", section, tenant, course);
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
        j.update("INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position) VALUES (?, ?, ?, ?, ?, 'Paquete', ?)",
                id, tenant, course, section, kind, nextPosition++);
        return id;
    }

    private UUID activity() {
        UUID id = item("SCORM");
        j.update("INSERT INTO scorm_activity(item_id, tenant_id) VALUES (?, ?)", id, tenant);
        return id;
    }

    private UUID pkg(UUID activity, String status, String reason, boolean current) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO scorm_package(id, tenant_id, item_id, version, status, failure_reason, is_current, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                id, tenant, activity, "READY".equals(status) ? "1.2" : null, status, reason, current, user);
        return id;
    }

    private UUID sco(UUID pkg, String identifier, UUID parent, int position, String kind, String href, String parameters) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO scorm_sco(id, tenant_id, package_id, identifier, parent_id, position, title, kind, href, parameters) VALUES (?, ?, ?, ?, ?, ?, 'M', ?, ?, ?)",
                id, tenant, pkg, identifier, parent, position, kind, href, parameters);
        return id;
    }

    private UUID attempt(UUID activity, UUID pkg, int number, boolean finished) {
        UUID id = UUID.randomUUID();
        j.update("INSERT INTO scorm_attempt(id, tenant_id, item_id, user_id, number, package_id, finished_at) VALUES (?, ?, ?, ?, ?, ?, " + (finished ? "now()" : "NULL") + ")",
                id, tenant, activity, user, number, pkg);
        return id;
    }

    @Test
    void theNewTablesHaveForcedRls() {
        List<String> forced = j.queryForList("""
                SELECT relname FROM pg_class WHERE relname IN ('scorm_activity', 'scorm_package', 'scorm_sco', 'scorm_attempt', 'scorm_track')
                  AND relkind = 'r' AND relrowsecurity AND relforcerowsecurity ORDER BY 1""", String.class);
        assertThat(forced).containsExactly("scorm_activity", "scorm_attempt", "scorm_package", "scorm_sco", "scorm_track");
        List<String> policies = j.queryForList("""
                SELECT tablename FROM pg_policies WHERE policyname = 'tenant_isolation' AND tablename LIKE 'scorm\\_%' ORDER BY 1""", String.class);
        assertThat(policies).containsExactly("scorm_activity", "scorm_attempt", "scorm_package", "scorm_sco", "scorm_track");
    }

    @Test
    void onlyOneCurrentPackagePerActivity() {
        UUID a = activity();
        pkg(a, "READY", null, true);
        assertThatThrownBy(() -> pkg(a, "PROCESSING", null, true)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(pkg(a, "PROCESSING", null, false)).isNotNull();   // el reemplazo en proceso no es vigente
        assertThat(pkg(a, "READY", null, false)).isNotNull();        // ni un paquete anterior
        UUID other = activity();
        assertThat(pkg(other, "READY", null, true)).isNotNull();     // otra actividad no interfiere
    }

    @Test
    void onlyOneUnfinishedAttemptPerPerson() {
        UUID a = activity();
        UUID p = pkg(a, "READY", null, true);
        UUID first = attempt(a, p, 1, false);
        assertThatThrownBy(() -> attempt(a, p, 2, false)).isInstanceOf(DataIntegrityViolationException.class);
        j.update("UPDATE scorm_attempt SET finished_at = now() WHERE id = ?", first);
        assertThat(attempt(a, p, 2, false)).isNotNull();
        assertThatThrownBy(() -> attempt(a, p, 2, true)).isInstanceOf(DataIntegrityViolationException.class);   // número repetido
        assertThatThrownBy(() -> attempt(a, p, 0, true)).isInstanceOf(DataIntegrityViolationException.class);
        UUID other = activity();
        assertThat(attempt(other, pkg(other, "READY", null, true), 1, false)).isNotNull();   // otra actividad no interfiere
    }

    @Test
    void failedNeedsAReasonAndOnlyFailedHasOne() {
        UUID a = activity();
        assertThatThrownBy(() -> pkg(a, "FAILED", null, false)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> pkg(a, "READY", "not-zip", false)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> pkg(a, "FAILED", "otro", false)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> pkg(a, "BROKEN", null, false)).isInstanceOf(DataIntegrityViolationException.class);
        for (String reason : List.of("not-zip", "too-large", "too-many-files", "unsafe-path", "no-manifest", "bad-manifest", "no-launch",
                "unsupported", "quota", "storage")) {
            assertThat(pkg(a, "FAILED", reason, false)).as(reason).isNotNull();
        }
        assertThat(pkg(a, "PROCESSING", null, false)).isNotNull();
        assertThat(pkg(a, "UNAVAILABLE", null, false)).isNotNull();
        // un paquete listo siempre tiene versión; mientras procesa no la tiene
        assertThatThrownBy(() -> j.update("INSERT INTO scorm_package(id, tenant_id, item_id, status) VALUES (?, ?, ?, 'READY')", UUID.randomUUID(), tenant, a))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> j.update("INSERT INTO scorm_package(id, tenant_id, item_id, version, status) VALUES (?, ?, ?, '1.3', 'READY')", UUID.randomUUID(), tenant, a))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(j.update("INSERT INTO scorm_package(id, tenant_id, item_id, version, status) VALUES (?, ?, ?, '2004', 'READY')", UUID.randomUUID(), tenant, a))
                .isEqualTo(1);
    }

    @Test
    void courseItemAcceptsScormAndAssetAcceptsScormPackage() {
        assertThat(item("SCORM")).isNotNull();
        assertThatThrownBy(() -> j.update(
                "INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, link_url) VALUES (?, ?, ?, ?, 'SCORM', 'T', ?, 'https://x.test')",
                UUID.randomUUID(), tenant, course, section, nextPosition++)).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("course_item_kind_ck");
        for (String kind : List.of("FORUM", "ASSIGNMENT", "QUIZ")) assertThat(item(kind)).as(kind).isNotNull();   // los anteriores siguen
        assertThatThrownBy(() -> item("OTHER")).isInstanceOf(DataIntegrityViolationException.class);

        String sql = "INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, owner_user_id, purpose) "
                + "VALUES (?, ?, ?, 'application/zip', 1, 'a.zip', 'PRIVATE', 'READY', ?, ?)";
        assertThat(j.update(sql, UUID.randomUUID(), tenant, "k/" + UUID.randomUUID(), user, "SCORM_PACKAGE")).isEqualTo(1);
        for (String purpose : List.of("BRANDING", "COURSE_MATERIAL", "COURSE_VIDEO", "SITE_IMAGE", "FORUM_ATTACHMENT", "ASSIGNMENT_SUBMISSION",
                "EVENT_COVER", "CERTIFICATE", "QUIZ_IMAGE")) {
            assertThat(j.update(sql, UUID.randomUUID(), tenant, "k/" + UUID.randomUUID(), user, purpose)).as(purpose).isEqualTo(1);
        }
        assertThatThrownBy(() -> j.update(sql, UUID.randomUUID(), tenant, "k/" + UUID.randomUUID(), user, "OTRO"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void scormIsAGradableActivityThatDefaultsToResources() {
        assertThat(ItemKind.SCORM.isActivity()).isTrue();
        assertThat(ItemKind.SCORM.isGradable()).isTrue();
        assertThat(ItemBlock.defaultFor(ItemKind.SCORM)).isEqualTo(ItemBlock.RESOURCES);
        assertThat(ItemBlock.defaultFor(ItemKind.QUIZ)).isEqualTo(ItemBlock.ASSESSMENT);        // el cuestionario no cambia
        assertThat(ItemBlock.defaultFor(ItemKind.ASSIGNMENT)).isEqualTo(ItemBlock.ACTIVITIES);  // ni la tarea
    }

    @Test
    void activityDefaultsAndRules() {
        UUID ok = item("SCORM");
        j.update("INSERT INTO scorm_activity(item_id, tenant_id, open_at, close_at) VALUES (?, ?, '2030-01-01T00:00:00Z', '2030-01-02T00:00:00Z')", ok, tenant);
        assertThat(j.queryForObject("SELECT max_attempts || score_method || attempt_method || max_points || completion FROM scorm_activity WHERE item_id = ?",
                String.class, ok)).isEqualTo("1AVERAGEHIGHEST10.00ALL_SCOS");
        UUID bad = item("SCORM");
        for (String cols : new String[] {"open_at, close_at) VALUES (?, ?, '2030-01-02T00:00:00Z', '2030-01-02T00:00:00Z')",
                "max_attempts) VALUES (?, ?, 11)", "max_attempts) VALUES (?, ?, 0)", "max_points) VALUES (?, ?, 0)", "max_points) VALUES (?, ?, 1000.01)",
                "score_method) VALUES (?, ?, 'MEDIAN')", "attempt_method) VALUES (?, ?, 'BEST')", "completion) VALUES (?, ?, 'NEVER')"}) {
            assertThatThrownBy(() -> j.update("INSERT INTO scorm_activity(item_id, tenant_id, " + cols, bad, tenant))
                    .as(cols).isInstanceOf(DataIntegrityViolationException.class);
        }
        assertThat(j.update("INSERT INTO scorm_activity(item_id, tenant_id, max_attempts) VALUES (?, ?, NULL)", bad, tenant)).isEqualTo(1);   // ilimitados
    }

    /** R1: un SCO exige href; una carpeta no lo tiene; un recurso sin inicio puede no tenerlo. Los parámetros solo acompañan a un href. */
    @Test
    void scoNeedsHrefFolderHasNoneAndAnAssetMayLackIt() {
        UUID p = pkg(activity(), "READY", null, true);
        UUID root = sco(p, "ORG", null, 0, "FOLDER", null, null);
        assertThat(sco(p, "I1", root, 1, "SCO", "index.html", "?a=1")).isNotNull();
        assertThat(sco(p, "I2", root, 2, "ASSET", "glosario.html", null)).isNotNull();
        assertThat(sco(p, "I3", root, 3, "ASSET", null, null)).isNotNull();
        assertThatThrownBy(() -> sco(p, "X1", root, 4, "SCO", null, null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> sco(p, "X2", root, 4, "FOLDER", "a.html", null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> sco(p, "X3", root, 4, "ASSET", null, "?a=1")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> sco(p, "X4", root, 4, "LESSON", "a.html", null)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> sco(p, "I1", root, 4, "SCO", "otro.html", null)).isInstanceOf(DataIntegrityViolationException.class);   // identificador repetido
        assertThat(sco(pkg(activity(), "READY", null, true), "I1", null, 0, "SCO", "index.html", null)).isNotNull();   // en otro paquete sí
    }

    /** R11: la aplicación limita el JSON compacto a 256 KiB; la base solo es un respaldo de 384 KiB sobre su texto. */
    @Test
    void trackStatesScoreAndCmiBackstop() {
        UUID a = activity();
        UUID p = pkg(a, "READY", null, true);
        UUID s = sco(p, "I1", null, 0, "SCO", "index.html", null);
        UUID t = attempt(a, p, 1, false);
        String sql = "INSERT INTO scorm_track(id, tenant_id, attempt_id, sco_id, completion, success, score, cmi) VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb)";
        String big = "{\"cmi.suspend_data\":\"" + "x".repeat(300 * 1024) + "\"}";
        assertThat(j.update(sql, UUID.randomUUID(), tenant, t, s, "COMPLETED", "PASSED", 0.85, big)).isEqualTo(1);
        assertThat(j.queryForObject("SELECT seq || ':' || total_seconds || ':' || session_seconds FROM scorm_track WHERE attempt_id = ?", String.class, t))
                .isEqualTo("0:0:0");
        assertThatThrownBy(() -> j.update(sql, UUID.randomUUID(), tenant, t, s, "INCOMPLETE", "UNKNOWN", null, "{}"))
                .isInstanceOf(DataIntegrityViolationException.class);   // un seguimiento por intento y módulo
        j.update("DELETE FROM scorm_track WHERE attempt_id = ?", t);
        String tooBig = "{\"cmi.suspend_data\":\"" + "x".repeat(384 * 1024) + "\"}";
        assertThatThrownBy(() -> j.update(sql, UUID.randomUUID(), tenant, t, s, "INCOMPLETE", "UNKNOWN", null, tooBig))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> j.update(sql, UUID.randomUUID(), tenant, t, s, "INCOMPLETE", "UNKNOWN", null, "[1]"))
                .isInstanceOf(DataIntegrityViolationException.class);   // plano: elemento → valor
        assertThatThrownBy(() -> j.update(sql, UUID.randomUUID(), tenant, t, s, "BROWSED", "UNKNOWN", null, "{}"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> j.update(sql, UUID.randomUUID(), tenant, t, s, "INCOMPLETE", "PASSING", null, "{}"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> j.update(sql, UUID.randomUUID(), tenant, t, s, "INCOMPLETE", "UNKNOWN", 1.01, "{}"))
                .isInstanceOf(DataIntegrityViolationException.class);   // la nota normalizada va de 0 a 1
        assertThat(j.update(sql, UUID.randomUUID(), tenant, t, s, "NOT_ATTEMPTED", "FAILED", 0, "{}")).isEqualTo(1);
    }

    @Test
    void deletingTheItemRemovesTheActivityPackagesAttemptsAndTracks() {
        UUID a = activity();
        UUID p = pkg(a, "READY", null, true);
        UUID root = sco(p, "ORG", null, 0, "FOLDER", null, null);
        UUID s = sco(p, "I1", root, 1, "SCO", "index.html", null);
        UUID t = attempt(a, p, 1, true);
        j.update("INSERT INTO scorm_track(id, tenant_id, attempt_id, sco_id) VALUES (?, ?, ?, ?)", UUID.randomUUID(), tenant, t, s);
        // un paquete con intentos no se puede borrar suelto (el barrido solo borra los que no tienen)
        assertThatThrownBy(() -> j.update("DELETE FROM scorm_package WHERE id = ?", p)).isInstanceOf(DataIntegrityViolationException.class);
        j.update("DELETE FROM course_item WHERE id = ?", a);
        // por institución: esta conexión no pasa por la RLS y ve las filas que dejan otras pruebas
        for (String table : new String[] {"scorm_activity", "scorm_package", "scorm_sco", "scorm_attempt", "scorm_track"}) {
            assertThat(j.queryForObject("SELECT count(*) FROM " + table + " WHERE tenant_id = ?", Integer.class, tenant)).as(table).isZero();
        }
    }

    @Test
    void deletingTheZipAssetKeepsThePackage() {
        UUID asset = UUID.randomUUID();
        j.update("INSERT INTO asset(id, tenant_id, storage_key, content_type, size_bytes, original_filename, visibility, status, owner_user_id, purpose) "
                + "VALUES (?, ?, ?, 'application/zip', 1, 'a.zip', 'PRIVATE', 'READY', ?, 'SCORM_PACKAGE')", asset, tenant, "k/" + asset, user);
        UUID a = activity();
        UUID p = UUID.randomUUID();
        j.update("INSERT INTO scorm_package(id, tenant_id, item_id, asset_id) VALUES (?, ?, ?, ?)", p, tenant, a, asset);
        assertThat(j.queryForObject("SELECT status || ':' || is_current || ':' || unzipped_bytes || ':' || file_count FROM scorm_package WHERE id = ?",
                String.class, p)).isEqualTo("PROCESSING:false:0:0");
        j.update("DELETE FROM asset WHERE id = ?", asset);
        assertThat(j.queryForObject("SELECT count(*) FROM scorm_package WHERE id = ? AND asset_id IS NULL", Integer.class, p)).isEqualTo(1);
    }
}
