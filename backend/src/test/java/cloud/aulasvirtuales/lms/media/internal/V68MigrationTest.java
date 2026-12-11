package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * Class: V68MigrationTest
 *
 * V68 removes Bunny Stream: it deletes the Bunny videos of every institution together with their course items. As in
 * production, the migration runs as a table owner that is NOT a superuser, so FORCE ROW LEVEL SECURITY applies to it and a
 * naive DELETE would not see a single row. The superuser connection is only used to seed and to inspect the data.
 */
class V68MigrationTest extends AbstractIntegrationTest {

    static final String OWNER = "v68_owner_nosuper";

    @Autowired Environment env;

    DriverManagerDataSource admin;
    DriverManagerDataSource owner;
    JdbcTemplate su;
    JdbcTemplate app;
    String database;

    /** Ids of everything seeded for one institution. */
    record Seed(UUID tenant, UUID course, UUID section, UUID otherSection,
                UUID bunnyReady, UUID bunnyPending, UUID youTube, UUID service,
                UUID pageItem, UUID bunnyItem, UUID youTubeItem, UUID bunnyPendingItem, UUID serviceItem, UUID lonelyBunnyItem,
                UUID bunnySpace, UUID youTubeSpace, UUID wallSpace, UUID bunnyPost, UUID youTubePost) { }

    @BeforeEach
    void databaseAtV67OwnedByANonSuperuser() {
        String url = env.getRequiredProperty("spring.flyway.url");
        String user = env.getRequiredProperty("spring.flyway.user");
        String password = env.getRequiredProperty("spring.flyway.password");
        admin = new DriverManagerDataSource(url, user, password);
        JdbcTemplate cluster = new JdbcTemplate(admin);
        cluster.execute("DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '" + OWNER + "') THEN "
                + "CREATE ROLE " + OWNER + " LOGIN PASSWORD 'owner' NOSUPERUSER NOBYPASSRLS; END IF; END $$");
        database = "v68_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        cluster.execute("CREATE DATABASE " + database + " OWNER " + OWNER);
        String dbUrl = url.replaceFirst("(jdbc:postgresql://[^/]+/)[^?]*", "$1" + database);
        owner = new DriverManagerDataSource(dbUrl, OWNER, "owner");
        JdbcTemplate o = new JdbcTemplate(owner);
        o.execute("GRANT USAGE ON SCHEMA public TO aulas_app");
        o.execute("ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO aulas_app");
        migrateTo("67");
        su = new JdbcTemplate(new DriverManagerDataSource(dbUrl, user, password));
        app = new JdbcTemplate(new DriverManagerDataSource(dbUrl, "aulas_app", "aulas_app"));
    }

    @AfterEach
    void dropDatabase() {
        new JdbcTemplate(admin).execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
    }

    private void migrateTo(String version) {
        Flyway.configure().dataSource(owner).locations("classpath:db/migration").target(version).load().migrate();
    }

    @Test
    void theMigrationOwnerIsReallySubjectToRowLevelSecurity() {
        assertThat(new JdbcTemplate(owner).queryForObject(
                "SELECT rolsuper OR rolbypassrls FROM pg_roles WHERE rolname = current_user", Boolean.class)).isFalse();
        Seed a = seed("v68-probe", "ACTIVE", "BUNNY");
        assertThat(new JdbcTemplate(owner).update("DELETE FROM course_item WHERE id = ?", a.bunnyItem())).isZero();
    }

    @Test
    void bunnyVideosAndTheirItemsAreDeletedInEveryInstitutionAndTheRestSurvives() {
        Seed a = seed("v68-a", "ACTIVE", "BUNNY");
        Seed b = seed("v68-b", "SUSPENDED", "VIDEO_SERVICE");

        migrateTo("68");

        assertThat(su.queryForObject("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1",
                String.class)).isEqualTo("68");
        assertThat(su.queryForObject("SELECT count(*) FROM media_video WHERE provider = 'BUNNY'", Integer.class)).isZero();
        for (Seed s : List.of(a, b)) {
            assertThat(ids("SELECT id FROM media_video WHERE tenant_id = ?", s.tenant()))
                    .containsExactlyInAnyOrder(s.youTube(), s.service());
            assertThat(ids("SELECT id FROM course_item WHERE tenant_id = ?", s.tenant()))
                    .containsExactlyInAnyOrder(s.pageItem(), s.youTubeItem(), s.serviceItem());
            // the surviving items keep their order and are renumbered without gaps, as when an item is deleted from the app
            assertThat(ids("SELECT id FROM course_item WHERE section_id = ? ORDER BY position", s.section()))
                    .containsExactly(s.pageItem(), s.youTubeItem(), s.serviceItem());
            assertThat(su.queryForList("SELECT position FROM course_item WHERE section_id = ? ORDER BY position", Integer.class, s.section()))
                    .containsExactly(0, 1, 2);
            assertThat(ids("SELECT id FROM course_item WHERE section_id = ?", s.otherSection())).isEmpty();
            assertThat(ids("SELECT id FROM course_section WHERE tenant_id = ?", s.tenant()))
                    .containsExactlyInAnyOrder(s.section(), s.otherSection());
            // progress of the deleted items is gone; the rest stays
            assertThat(ids("SELECT item_id FROM item_progress WHERE tenant_id = ?", s.tenant())).containsExactly(s.youTubeItem());
            // the comment space of a deleted video goes with its topics and posts; the wall and the other video space stay
            assertThat(ids("SELECT id FROM forum_space WHERE tenant_id = ?", s.tenant()))
                    .containsExactlyInAnyOrder(s.youTubeSpace(), s.wallSpace());
            assertThat(ids("SELECT space_id FROM forum_video WHERE tenant_id = ?", s.tenant())).containsExactly(s.youTubeSpace());
            assertThat(ids("SELECT id FROM forum_post WHERE tenant_id = ?", s.tenant())).containsExactly(s.youTubePost());
        }
    }

    @Test
    void quotasQueueSettingsAndSchemaNoLongerKnowBunny() {
        Seed a = seed("v68-c", "ACTIVE", "BUNNY");
        Seed b = seed("v68-d", "ACTIVE", "VIDEO_SERVICE");
        su.update("INSERT INTO media_remote_deletion(id, provider, library_id, external_id) VALUES (?, 'BUNNY', '123', ?)",
                UUID.randomUUID(), UUID.randomUUID().toString());
        su.update("INSERT INTO media_remote_deletion(id, provider, library_id, external_id) VALUES (?, 'VIDEO_SERVICE', 'prj_x', 'vid_x')",
                UUID.randomUUID());
        for (String key : List.of("media.bunny.library_id", "media.bunny.api_key", "media.bunny.token_key", "media.bunny.readonly_key",
                "media.bunny.cdn_host", "media.videoservice.project_id")) {
            su.update("INSERT INTO platform_setting(key, value_plain) VALUES (?, 'x')", key);
        }

        migrateTo("68");

        assertThat(su.queryForObject("SELECT video_provider FROM tenant_quota WHERE tenant_id = ?", String.class, a.tenant())).isNull();
        assertThat(su.queryForObject("SELECT video_bytes_limit FROM tenant_quota WHERE tenant_id = ?", Long.class, a.tenant()))
                .isEqualTo(1000L);
        assertThat(su.queryForObject("SELECT video_provider FROM tenant_quota WHERE tenant_id = ?", String.class, b.tenant()))
                .isEqualTo("VIDEO_SERVICE");
        assertThat(su.queryForList("SELECT provider FROM media_remote_deletion", String.class)).containsExactly("VIDEO_SERVICE");
        assertThat(su.queryForList("SELECT key FROM platform_setting WHERE key LIKE 'media.%'", String.class))
                .containsExactly("media.videoservice.project_id");

        assertThat(su.queryForObject("SELECT to_regclass('public.media_collection')::text", String.class)).isNull();
        assertThat(su.queryForObject("SELECT to_regprocedure('public.media_video_tenant(text)')::text", String.class)).isNull();
        assertThat(su.queryForObject("SELECT to_regclass('public.media_video_stale_upload_idx')::text", String.class)).isNull();
        assertThat(su.queryForObject("SELECT to_regclass('public.media_video_bunny_uq')::text", String.class)).isNull();
        assertThat(su.queryForObject("""
                SELECT column_default FROM information_schema.columns
                 WHERE table_schema = 'public' AND table_name = 'media_remote_deletion' AND column_name = 'provider'""", String.class)).isNull();

        assertThatThrownBy(() -> video(a.tenant(), UUID.randomUUID(), "BUNNY", UUID.randomUUID().toString(), "READY"))
                .hasMessageContaining("media_video_provider_check");
        assertThatThrownBy(() -> su.update("UPDATE tenant_quota SET video_provider = 'BUNNY' WHERE tenant_id = ?", a.tenant()))
                .hasMessageContaining("tenant_quota_video_provider_check");
        assertThatThrownBy(() -> su.update(
                "INSERT INTO media_remote_deletion(id, provider, library_id, external_id) VALUES (?, 'BUNNY', '1', 'y')", UUID.randomUUID()))
                .hasMessageContaining("media_remote_deletion_provider_check");
    }

    @Test
    void rowLevelSecurityIsStillForcedAfterwards() {
        Seed a = seed("v68-e", "ACTIVE", "BUNNY");

        migrateTo("68");

        assertThat(su.queryForList("""
                SELECT relname FROM pg_class
                 WHERE relname IN ('media_video','course_item','course_section','item_progress','forum_space','forum_video',
                                   'forum_topic','forum_post','tenant_quota')
                   AND NOT (relrowsecurity AND relforcerowsecurity)""", String.class)).isEmpty();
        assertThat(app.queryForObject("SELECT count(*) FROM media_video", Integer.class)).isZero();
        assertThat(app.queryForObject("SELECT count(*) FROM course_item", Integer.class)).isZero();
        // the lookup used by the video service webhook keeps working without a tenant context
        assertThat(app.queryForObject("SELECT media_video_tenant_by_provider('VIDEO_SERVICE', ?)", UUID.class, serviceExternalId(a.service())))
                .isEqualTo(a.tenant());
    }

    @Test
    void anInstallationWithoutBunnyDataMigratesCleanly() {
        migrateTo("68");

        assertThat(su.queryForObject("SELECT count(*) FROM media_video", Integer.class)).isZero();
    }

    // ------------------------------------------------------------------ seeding (superuser: bypasses RLS)

    private List<UUID> ids(String sql, Object arg) {
        return su.queryForList(sql, UUID.class, arg);
    }

    private static String serviceExternalId(UUID id) {
        return "vid_" + id.toString().replace("-", "").substring(0, 26).toUpperCase();
    }

    private void video(UUID tenant, UUID id, String provider, String externalId, String status) {
        su.update("INSERT INTO media_video(id, tenant_id, provider, external_id, title, status) VALUES (?, ?, ?, ?, 'V', ?)",
                id, tenant, provider, externalId, status);
    }

    private void videoItem(UUID tenant, UUID course, UUID section, UUID id, UUID video, int position) {
        su.update("INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, video_id) VALUES (?, ?, ?, ?, 'VIDEO', 'I', ?, ?)",
                id, tenant, course, section, position, video);
    }

    private void progress(UUID tenant, UUID course, UUID item, UUID user) {
        su.update("INSERT INTO item_progress(tenant_id, user_id, item_id, course_id, watched_seconds, completed_at, completed_by) VALUES (?, ?, ?, ?, 10, now(), 'AUTO')",
                tenant, user, item, course);
    }

    private UUID videoSpace(UUID tenant, UUID course, UUID item, UUID post) {
        UUID space = UUID.randomUUID();
        UUID topic = UUID.randomUUID();
        su.update("INSERT INTO forum_space(id, tenant_id, course_id, kind) VALUES (?, ?, ?, 'VIDEO')", space, tenant, course);
        su.update("INSERT INTO forum_video(space_id, tenant_id, item_id) VALUES (?, ?, ?)", space, tenant, item);
        su.update("INSERT INTO forum_topic(id, tenant_id, space_id, category, title, video_second) VALUES (?, ?, ?, 'QUESTIONS', 'T', 3)",
                topic, tenant, space);
        su.update("INSERT INTO forum_post(id, tenant_id, topic_id, depth, body) VALUES (?, ?, ?, 0, 'B')", post, tenant, topic);
        return space;
    }

    /**
     * Function: seed
     *
     * One institution with a section holding a page, a Bunny video, a YouTube video, another Bunny video (still uploading) and a
     * video service video, plus a second section whose only item is a Bunny video; progress and video comments on some of them.
     */
    private Seed seed(String slug, String status, String videoProvider) {
        UUID tenant = UUID.randomUUID();
        su.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, ?, ?)", tenant, slug, slug, status);
        Long node = su.queryForObject("INSERT INTO scope_node(tenant_id, level, path, version) VALUES (?, 50, '1'::ltree, 0) RETURNING id",
                Long.class, tenant);
        UUID course = UUID.randomUUID();
        su.update("INSERT INTO course(id, tenant_id, node_id, short_name, full_name) VALUES (?, ?, ?, 'c', 'C')", course, tenant, node);
        UUID section = UUID.randomUUID();
        UUID otherSection = UUID.randomUUID();
        su.update("INSERT INTO course_section(id, tenant_id, course_id, title, position) VALUES (?, ?, ?, 'S', 0)", section, tenant, course);
        su.update("INSERT INTO course_section(id, tenant_id, course_id, title, position) VALUES (?, ?, ?, 'S2', 1)", otherSection, tenant, course);

        UUID bunnyReady = UUID.randomUUID();
        UUID bunnyPending = UUID.randomUUID();
        UUID bunnyLonely = UUID.randomUUID();
        UUID bunnyWithoutItem = UUID.randomUUID();
        UUID youTube = UUID.randomUUID();
        UUID service = UUID.randomUUID();
        video(tenant, bunnyReady, "BUNNY", UUID.randomUUID().toString(), "READY");
        video(tenant, bunnyPending, "BUNNY", UUID.randomUUID().toString(), "UPLOADING");
        video(tenant, bunnyLonely, "BUNNY", UUID.randomUUID().toString(), "FAILED");
        video(tenant, bunnyWithoutItem, "BUNNY", UUID.randomUUID().toString(), "CREATED");
        video(tenant, youTube, "YOUTUBE", "dQw4w9WgXcQ", "READY");
        video(tenant, service, "VIDEO_SERVICE", serviceExternalId(service), "READY");

        UUID pageItem = UUID.randomUUID();
        UUID bunnyItem = UUID.randomUUID();
        UUID youTubeItem = UUID.randomUUID();
        UUID bunnyPendingItem = UUID.randomUUID();
        UUID serviceItem = UUID.randomUUID();
        UUID lonelyBunnyItem = UUID.randomUUID();
        videoItem(tenant, course, section, bunnyItem, bunnyReady, 0);
        su.update("INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, page_html, page_doc) VALUES (?, ?, ?, ?, 'PAGE', 'P', 1, '<p/>', '{}'::jsonb)",
                pageItem, tenant, course, section);
        videoItem(tenant, course, section, youTubeItem, youTube, 2);
        videoItem(tenant, course, section, bunnyPendingItem, bunnyPending, 3);
        videoItem(tenant, course, section, serviceItem, service, 4);
        videoItem(tenant, course, otherSection, lonelyBunnyItem, bunnyLonely, 0);

        UUID user = UUID.randomUUID();
        progress(tenant, course, bunnyItem, user);
        progress(tenant, course, youTubeItem, user);

        UUID bunnyPost = UUID.randomUUID();
        UUID youTubePost = UUID.randomUUID();
        UUID bunnySpace = videoSpace(tenant, course, bunnyItem, bunnyPost);
        UUID youTubeSpace = videoSpace(tenant, course, youTubeItem, youTubePost);
        UUID wallSpace = UUID.randomUUID();
        su.update("INSERT INTO forum_space(id, tenant_id, course_id, kind) VALUES (?, ?, ?, 'WALL')", wallSpace, tenant, course);

        su.update("INSERT INTO tenant_quota(tenant_id, video_bytes_limit, video_provider) VALUES (?, 1000, ?)", tenant, videoProvider);
        su.update("INSERT INTO media_collection(tenant_id, library_id, collection_id) VALUES (?, '123', 'col')", tenant);

        return new Seed(tenant, course, section, otherSection, bunnyReady, bunnyPending, youTube, service, pageItem, bunnyItem, youTubeItem,
                bunnyPendingItem, serviceItem, lonelyBunnyItem, bunnySpace, youTubeSpace, wallSpace, bunnyPost, youTubePost);
    }
}
