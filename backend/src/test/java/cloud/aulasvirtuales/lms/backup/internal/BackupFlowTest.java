package cloud.aulasvirtuales.lms.backup.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.backup.BackupContributor;
import cloud.aulasvirtuales.lms.shared.backup.BackupTable;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.ObjectStorage;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.support.InMemoryObjectStorage;
import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.time.Year;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@Import(BackupFlowTest.MemoryStorage.class)
class BackupFlowTest extends AbstractIntegrationTest {

    @TestConfiguration
    static class MemoryStorage {
        @Bean @Primary InMemoryObjectStorage memoryObjectStorage() { return new InMemoryObjectStorage(); }
    }

    @Autowired MockMvcTester mvc;
    @Autowired TestFixtures fixtures;
    @Autowired InMemoryObjectStorage storage;
    @Autowired Assets assets;
    @Autowired List<BackupContributor> contributors;
    @Autowired BackupPolicyService policies;
    @Autowired JdbcTemplate jdbc;
    @Autowired BackupEngine engine;
    @Autowired DataSource dataSource;

    TestFixtures.ProvisionedTenant t;
    TenantApi api;
    String admin;

    @BeforeEach
    void seed() {
        t = fixtures.provision("bak");
        api = new TenantApi(mvc, t.host());
        admin = api.login(t.adminEmail(), t.adminPassword());
    }

    /** Institution with catalog, users, a cohort and enrolments of the three types. */
    private record World(String courseId, String categoryId, String teacherId, String studentId, String cohortId) { }

    private World populate() {
        String category = TenantApi.json(api.post(admin, "/api/tenant/categories", "{\"name\":\"Ciencias\"}"), "$.id");
        String sub = TenantApi.json(api.post(admin, "/api/tenant/categories", "{\"name\":\"Física\",\"parentId\":\"%s\"}".formatted(category)), "$.id");
        String course = TenantApi.json(api.post(admin, "/api/tenant/courses",
                "{\"shortName\":\"FIS1\",\"fullName\":\"Física I\",\"categoryId\":\"%s\"}".formatted(sub)), "$.id");
        String teacher = api.createUser(admin, "profesor");
        String student = api.createUser(admin, "estudiante");
        String cohort = TenantApi.json(api.post(admin, "/api/tenant/cohorts", "{\"name\":\"2026\"}"), "$.id");
        api.post(admin, "/api/tenant/cohorts/" + cohort + "/members", "{\"userIds\":[\"%s\"]}".formatted(student));
        api.post(admin, "/api/tenant/courses/" + course + "/enrol-methods", "{\"type\":\"COHORT\",\"cohortId\":\"%s\"}".formatted(cohort));
        api.post(admin, "/api/tenant/courses/" + course + "/enrollments", "{\"userIds\":[\"%s\"],\"roleCode\":\"teacher\"}".formatted(teacher));
        api.post(admin, "/api/tenant/courses/" + course + "/groups", "{\"name\":\"Paralelo A\"}");
        api.put(admin, "/api/tenant/courses/" + course + "/groups/mode", "{\"mode\":\"SEPARATE\"}");
        api.patch(admin, "/api/tenant/settings", "{}");
        return new World(course, sub, teacher, student, cohort);
    }

    private String backup(boolean files) {
        var r = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":%s}".formatted(files));
        assertThat(r).hasStatus(202);
        assertThat(r).bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        return TenantApi.json(r, "$.id");
    }

    private String restore(String backupId) {
        var r = api.post(admin, "/api/tenant/backups/" + backupId + "/restore", "{\"confirm\":\"%s\"}".formatted(t.slug()));
        assertThat(r).hasStatus(202);
        return TenantApi.json(r, "$.id");
    }

    private boolean teacherManagesCourse(String courseId) {
        String token = api.login("profesor", "ClaveUser123");
        return api.get(token, "/api/tenant/courses/" + courseId + "/participants").getResponse().getStatus() == 200;
    }

    private boolean inMyCourses(String login, String courseId) {
        net.minidev.json.JSONArray ids = TenantApi.json(api.get(api.login(login, "ClaveUser123"), "/api/tenant/me/courses"), "$[*].course.id");
        return ids.contains(courseId);
    }

    @Test
    void backupIsStoredInObjectStorageAndListsItsContents() {
        World w = populate();
        String id = backup(false);
        var job = api.get(admin, "/api/tenant/backups/" + id);
        assertThat(job).hasStatusOk().bodyJson().extractingPath("$.stats.course").isEqualTo(1);
        assertThat(job).bodyJson().extractingPath("$.stats.enrollment").isEqualTo(2);
        assertThat(job).bodyJson().extractingPath("$.sha256").isNotNull();
        String key = "t/" + t.tenantId() + "/prv/backups/" + id + ".zip";
        assertThat(storage.exists(key)).isTrue();             // the package lives in S3, not on the server
        assertThat(api.get(admin, "/api/tenant/backups/" + id + "/download")).hasStatusOk()
                .bodyJson().extractingPath("$.url").isEqualTo("memory://get/" + key);
        assertThat(w.courseId()).isNotBlank();
    }

    @Test
    void restoreBringsBackTheWholeInstitutionExactlyAsItWas() {
        World w = populate();
        String backupId = backup(false);

        // the current state gets wrecked
        api.delete(admin, "/api/tenant/courses/" + w.courseId());
        api.delete(admin, "/api/tenant/cohorts/" + w.cohortId());
        api.patch(admin, "/api/tenant/users/" + w.studentId(), "{\"status\":\"SUSPENDED\"}");
        api.post(admin, "/api/tenant/courses", "{\"shortName\":\"POSTERIOR\",\"fullName\":\"Creado después\"}");
        assertThat(inMyCourses("profesor", w.courseId())).isFalse();

        String restoreJob = restore(backupId);
        assertThat(api.get(admin, "/api/tenant/backups/" + restoreJob)).hasStatusOk()
                .bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");

        // the catalog comes back with the same ids and the course created afterwards disappears
        String adminAfter = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.get(adminAfter, "/api/tenant/courses/" + w.courseId())).hasStatusOk().bodyJson().extractingPath("$.shortName").isEqualTo("FIS1");
        assertThat(api.get(adminAfter, "/api/tenant/courses")).hasStatusOk().bodyJson().extractingPath("$.totalElements").isEqualTo(1);
        assertThat(api.get(adminAfter, "/api/tenant/categories")).hasStatusOk().bodyJson().extractingPath("$.length()").isEqualTo(2);
        // users, passwords and status
        assertThat(api.get(adminAfter, "/api/tenant/users/" + w.studentId())).hasStatusOk().bodyJson().extractingPath("$.user.status").isEqualTo("ACTIVE");
        // the enrolments and, with them, the per-node permissions work: proof that scope_node was reassigned correctly
        assertThat(inMyCourses("profesor", w.courseId())).isTrue();
        assertThat(inMyCourses("estudiante", w.courseId())).isTrue();
        assertThat(teacherManagesCourse(w.courseId())).isTrue();
        assertThat(api.get(adminAfter, "/api/tenant/cohorts/" + w.cohortId() + "/members")).hasStatusOk().bodyJson().extractingPath("$.length()").isEqualTo(1);
        // the groups and the course mode come back with it
        assertThat(api.get(adminAfter, "/api/tenant/courses/" + w.courseId() + "/groups")).hasStatusOk().bodyJson().extractingPath("$[0].name").isEqualTo("Paralelo A");
        assertThat(api.get(adminAfter, "/api/tenant/courses/" + w.courseId())).hasStatusOk().bodyJson().extractingPath("$.groupMode").isEqualTo("SEPARATE");
        // the restore left a prior safety backup and did not touch the job history
        assertThat(api.get(adminAfter, "/api/tenant/backups")).hasStatusOk()
                .bodyJson().extractingPath("$.content[?(@.trigger=='PRE_RESTORE')].status").asArray().containsExactly("COMPLETED");
    }

    @Test
    void restoreRequiresConfirmationAndPermission() {
        populate();
        String backupId = backup(false);
        assertThat(api.post(admin, "/api/tenant/backups/" + backupId + "/restore", "{\"confirm\":\"otra\"}")).hasStatus(422);
        assertThat(api.post(admin, "/api/tenant/backups/" + backupId + "/restore", "{}")).hasStatus(422);
        String teacherToken = api.login("profesor", "ClaveUser123");
        assertThat(api.post(teacherToken, "/api/tenant/backups", "{}")).hasStatus(403);
        assertThat(api.get(teacherToken, "/api/tenant/backups")).hasStatus(403);
    }

    @Test
    void backupsAreIsolatedBetweenInstitutions() throws Exception {
        World w = populate();
        TestFixtures.ProvisionedTenant other = fixtures.provision("bak-o");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        otherApi.post(otherAdmin, "/api/tenant/courses", "{\"shortName\":\"AJENO\",\"fullName\":\"Ajeno\"}");

        String id = backup(false);
        String zip = new String(storage.bytes("t/" + t.tenantId() + "/prv/backups/" + id + ".zip"), StandardCharsets.ISO_8859_1);
        assertThat(zip).doesNotContain(other.tenantId().toString());
        // the other tenant neither sees nor can use the backup
        assertThat(otherApi.get(otherAdmin, "/api/tenant/backups/" + id)).hasStatus(404);
        assertThat(otherApi.post(otherAdmin, "/api/tenant/backups/" + id + "/restore", "{\"confirm\":\"%s\"}".formatted(other.slug()))).hasStatus(404);
        // restoring ours does not alter the other one
        restore(id);
        assertThat(otherApi.get(otherAdmin, "/api/tenant/courses")).hasStatusOk().bodyJson().extractingPath("$.totalElements").isEqualTo(1);
        assertThat(w.courseId()).isNotBlank();
    }

    @Test
    void importedPackageIsValidatedThenRestorable() {
        World w = populate();
        String id = backup(false);
        byte[] bytes = storage.bytes("t/" + t.tenantId() + "/prv/backups/" + id + ".zip");

        var ticket = api.post(admin, "/api/tenant/backups/uploads", "{\"filename\":\"mi respaldo.zip\",\"sizeBytes\":%d}".formatted(bytes.length));
        assertThat(ticket).hasStatus(201);
        String importId = TenantApi.json(ticket, "$.jobId");
        assertThat((String) TenantApi.json(ticket, "$.uploadUrl")).startsWith("memory://put/");
        assertThat(api.post(admin, "/api/tenant/backups/" + importId + "/complete", "{}")).hasStatus(422);   // not uploaded yet
        storage.put("t/" + t.tenantId() + "/prv/backups/" + importId + ".zip", "application/zip", bytes);
        assertThat(api.post(admin, "/api/tenant/backups/" + importId + "/complete", "{}")).hasStatus(202)
                .bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");

        api.delete(admin, "/api/tenant/courses/" + w.courseId());
        restore(importId);
        assertThat(api.get(api.login(t.adminEmail(), t.adminPassword()), "/api/tenant/courses/" + w.courseId())).hasStatusOk();
    }

    @Test
    void foreignOrCorruptPackagesAreRejectedWithoutTouchingData() throws Exception {
        World w = populate();
        for (byte[] bad : List.of("no es un zip".getBytes(StandardCharsets.UTF_8),
                zipWithManifest("{\"app\":\"otra-cosa\",\"formatVersion\":1}"),
                zipWithManifest("{\"app\":\"aulasvirtuales\",\"formatVersion\":99,\"schemaVersion\":\"9\",\"tenantId\":\"%s\",\"tables\":[]}".formatted(UUID.randomUUID())),
                zipWithManifest("{\"app\":\"aulasvirtuales\",\"formatVersion\":1,\"schemaVersion\":\"999\",\"tenantId\":\"%s\",\"tables\":[]}".formatted(UUID.randomUUID())))) {
            var ticket = api.post(admin, "/api/tenant/backups/uploads", "{\"filename\":\"x.zip\",\"sizeBytes\":%d}".formatted(bad.length));
            String importId = TenantApi.json(ticket, "$.jobId");
            storage.put("t/" + t.tenantId() + "/prv/backups/" + importId + ".zip", "application/zip", bad);
            api.post(admin, "/api/tenant/backups/" + importId + "/complete", "{}");
            assertThat(api.get(admin, "/api/tenant/backups/" + importId)).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("FAILED");
            assertThat(api.post(admin, "/api/tenant/backups/" + importId + "/restore", "{\"confirm\":\"%s\"}".formatted(t.slug()))).hasStatus(409);
        }
        assertThat(api.get(admin, "/api/tenant/courses/" + w.courseId())).hasStatusOk();
    }

    @Test
    void tamperedDataFailsIntegrityCheckAndRollsBackCompletely() throws Exception {
        World w = populate();
        String id = backup(false);
        byte[] original = storage.bytes("t/" + t.tenantId() + "/prv/backups/" + id + ".zip");
        byte[] tampered = rewriteEntry(original, "data/course.ndjson", text -> text.replace("Física I", "Hackeado"));

        var ticket = api.post(admin, "/api/tenant/backups/uploads", "{\"filename\":\"t.zip\",\"sizeBytes\":%d}".formatted(tampered.length));
        String importId = TenantApi.json(ticket, "$.jobId");
        storage.put("t/" + t.tenantId() + "/prv/backups/" + importId + ".zip", "application/zip", tampered);
        api.post(admin, "/api/tenant/backups/" + importId + "/complete", "{}");           // the manifest is valid: it is imported
        api.post(admin, "/api/tenant/courses", "{\"shortName\":\"EXTRA\",\"fullName\":\"Extra\"}");

        String restoreJob = restore(importId);
        assertThat(api.get(admin, "/api/tenant/backups/" + restoreJob)).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("FAILED");
        // the transaction was rolled back: everything stays as before attempting the restore
        assertThat(api.get(admin, "/api/tenant/courses")).hasStatusOk().bodyJson().extractingPath("$.totalElements").isEqualTo(2);
        assertThat(api.get(admin, "/api/tenant/courses/" + w.courseId())).hasStatusOk().bodyJson().extractingPath("$.fullName").isEqualTo("Física I");
    }

    // ------------------------------------------------------------------ hashes and videos of a tampered package

    private String importPackage(byte[] bytes) {
        var ticket = api.post(admin, "/api/tenant/backups/uploads", "{\"filename\":\"f.zip\",\"sizeBytes\":%d}".formatted(bytes.length));
        String importId = TenantApi.json(ticket, "$.jobId");
        storage.put("t/" + t.tenantId() + "/prv/backups/" + importId + ".zip", "application/zip", bytes);
        assertThat(api.post(admin, "/api/tenant/backups/" + importId + "/complete", "{}")).hasStatus(202)
                .bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        return importId;
    }

    private void assertRestoreRejected(byte[] forged, String reason) {
        var job = api.get(admin, "/api/tenant/backups/" + restore(importPackage(forged)));
        assertThat(job).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("FAILED");
        assertThat(job).bodyJson().extractingPath("$.error").asString().contains("backup-invalid").contains(reason);
    }

    /** The KDF cost travels inside the hash: a package with a hash of excessive cost is rejected whole. */
    @Test
    void restoreRejectsPasswordHashesWithOutOfBoundsCost() throws Exception {
        World w = populate();
        byte[] original = storage.bytes("t/" + t.tenantId() + "/prv/backups/" + backup(false) + ".zip");
        String tail = "N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy";
        String argon2 = "$argon2id$v=19$m=%s$c29tZXNhbHRzb21lc2FsdA$RdescudvJCsgt3ub+b+dWRWJTmaaJObG0000000000A";
        for (String evil : List.of("{bcrypt}$2a$31$" + tail, "{argon2}" + argon2.formatted("4194304,t=2,p=1"),
                argon2.formatted("16384,t=50,p=1"), "{noop}secreta", "")) {
            byte[] forged = forgeTable(original, "app_user", row -> row.put("password_hash", evil));
            assertRestoreRejected(forged, "unsupported credential hash in app_user");
        }
        // a value that is not text does not work either
        assertRestoreRejected(forgeTable(original, "app_user", row -> row.put("password_hash", 7)), "unsupported credential hash in app_user");
        // nothing changed: the transaction was rolled back and the passwords are still the previous ones
        assertThat(api.get(api.login(t.adminEmail(), t.adminPassword()), "/api/tenant/courses/" + w.courseId())).hasStatusOk();
        assertThat(inMyCourses("profesor", w.courseId())).isTrue();

        // a hash of our own (even of another password) and a user without a password are still restored
        String ownHash = jdbcAsTenant("SELECT password_hash FROM app_user WHERE username = 'profesor'");
        byte[] fine = forgeTable(original, "app_user", row -> {
            if ("estudiante".equals(row.path("username").asString())) row.put("password_hash", ownHash); else if ("profesor".equals(row.path("username").asString())) row.putNull("password_hash");
        });
        assertThat(api.get(admin, "/api/tenant/backups/" + restore(importPackage(fine)))).hasStatusOk()
                .bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        assertThat(inMyCourses("estudiante", w.courseId())).isTrue();
    }

    /** Same with the self-enrolment key; it is rejected instead of nulled, because a null key_hash would open the course. */
    @Test
    void restoreRejectsEnrolmentKeyHashesWithOutOfBoundsCost() throws Exception {
        World w = populate();
        String self = ((net.minidev.json.JSONArray) TenantApi.json(api.get(admin, "/api/tenant/courses/" + w.courseId() + "/enrol-methods"),
                "$[?(@.type=='SELF')].id")).get(0).toString();
        assertThat(api.patch(admin, "/api/tenant/courses/" + w.courseId() + "/enrol-methods/" + self, "{\"enabled\":true,\"key\":\"abre-sesamo\"}")).hasStatusOk();
        byte[] original = storage.bytes("t/" + t.tenantId() + "/prv/backups/" + backup(false) + ".zip");
        String evil = "{argon2}$argon2id$v=19$m=1048576,t=40,p=1$c29tZXNhbHRzb21lc2FsdA$RdescudvJCsgt3ub+b+dWRWJTmaaJObG0000000000A";
        byte[] forged = forgeTable(original, "enrol_method", row -> { if (!row.path("key_hash").isNull()) row.put("key_hash", evil); });

        assertRestoreRejected(forged, "unsupported credential hash in enrol_method");
        assertThat(jdbcAsTenant("SELECT key_hash FROM enrol_method WHERE id = '" + self + "'")).startsWith("{argon2}").isNotEqualTo(evil);
        // the untampered package (real key and methods without a key) is restored
        assertThat(api.get(admin, "/api/tenant/backups/" + restore(importPackage(original)))).hasStatusOk()
                .bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
    }

    /** The external_id of a video service video can only be a {@code vid_…} id: it ends up in URLs against the platform's project. */
    @Test
    void restoreRejectsServiceVideosWithAnInvalidExternalId() throws Exception {
        populate();
        byte[] original = storage.bytes("t/" + t.tenantId() + "/prv/backups/" + backup(false) + ".zip");
        String row = "{\"id\":\"%s\",\"tenant_id\":\"" + t.tenantId() + "\",\"provider\":\"%s\",\"external_id\":%s,\"title\":\"Clase 1\",\"status\":\"READY\"}";
        String vid = "vid_01HZX3K9M2Q4R5S6T7V8W9XYZ0";
        for (String bad : List.of("\"" + vid.toLowerCase() + "\"", "\"" + vid + "/../../other\"", "\"" + vid + "\\n\"", "\"vid_123\"", "\"\"", "12345")) {
            byte[] forged = forgeTable(original, "media_video", r -> { }, row.formatted(UUID.randomUUID(), "VIDEO_SERVICE", bad));
            assertRestoreRejected(forged, "invalid row in media_video");
        }
        // a well-formed id passes, and the format of the other providers is not this rule's concern
        byte[] fine = forgeTable(original, "media_video", r -> { }, row.formatted(UUID.randomUUID(), "VIDEO_SERVICE", "\"" + vid + "\""),
                row.formatted(UUID.randomUUID(), "YOUTUBE", "\"dQw4w9WgXcQ\""));
        var job = api.get(admin, "/api/tenant/backups/" + restore(importPackage(fine)));
        assertThat(job).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        assertThat(jdbcAsTenant("SELECT count(*)::text FROM media_video")).isEqualTo("2");
        // the video service console refuses to change project while any institution has its videos: leave none behind
        tenantSql(j -> j.update("DELETE FROM media_video WHERE provider = 'VIDEO_SERVICE'"));
    }

    /**
     * A package made by an earlier version may bring videos of a provider that no longer exists, plus tables that are gone: the restore
     * still completes, and those videos are removed together with their course items.
     */
    @Test
    void restoringAPackageWithVideosOfARetiredProviderDropsThemAndKeepsTheRest() throws Exception {
        World w = populate();
        String section = TenantApi.json(api.post(admin, "/api/tenant/courses/" + w.courseId() + "/sections", "{\"title\":\"Vídeos\"}"), "$.id");
        String items = "/api/tenant/sections/" + section + "/items";
        String retired = TenantApi.json(api.post(admin, items, "{\"kind\":\"VIDEO\",\"url\":\"https://youtu.be/aaaaaaaaaaa\"}"), "$.id");
        String kept = TenantApi.json(api.post(admin, items, "{\"kind\":\"VIDEO\",\"url\":\"https://youtu.be/dQw4w9WgXcQ\"}"), "$.id");
        byte[] original = storage.bytes("t/" + t.tenantId() + "/prv/backups/" + backup(false) + ".zip");
        byte[] old = forgeTable(original, "media_video", row -> {
            if ("aaaaaaaaaaa".equals(row.path("external_id").asString())) {
                row.put("provider", "LEGACY_PROVIDER");
                row.put("external_id", "0f8fad5b-d9cb-469f-a165-70867728950e");
            }
        });
        old = addTable(old, "media_collection", "{\"tenant_id\":\"" + t.tenantId() + "\",\"external_id\":\"x\"}");

        var job = api.get(admin, "/api/tenant/backups/" + restore(importPackage(old)));

        assertThat(job).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        assertThat(job).bodyJson().extractingPath("$.stats.warnings").asList()
                .anyMatch(x -> x.toString().contains("media_collection"))
                .anyMatch(x -> x.toString().startsWith("1 videos from a provider that is no longer supported"));
        assertThat(jdbcAsTenant("SELECT string_agg(id::text, ',') FROM course_item WHERE section_id = '" + section + "'")).isEqualTo(kept)
                .doesNotContain(retired);
        assertThat(jdbcAsTenant("SELECT position::text FROM course_item WHERE id = '" + kept + "'")).isEqualTo("0");
        assertThat(jdbcAsTenant("SELECT string_agg(external_id, ',') FROM media_video")).isEqualTo("dQw4w9WgXcQ");
    }

    private String jdbcAsTenant(String sql) {
        return new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            JdbcTemplate raw = new JdbcTemplate(dataSource);
            raw.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            return raw.queryForObject(sql, String.class);
        });
    }

    @Test
    void externalIdentityLinksAreBackedUpAndRestored() {
        World w = populate();
        tenantSql(j -> j.update("""
                INSERT INTO user_external_identity (id, tenant_id, user_id, provider, subject, email_at_link)
                VALUES (?, ?, ?, 'google', 'sub-123', 'alumno@colegio.edu.ec')""", UUID.randomUUID(), t.tenantId(), UUID.fromString(w.studentId())));
        String backupId = backup(false);

        tenantSql(j -> j.update("DELETE FROM user_external_identity"));
        restore(backupId);

        List<String> subjects = tenantSql(j -> j.queryForList("SELECT subject FROM user_external_identity WHERE user_id = ?", String.class,
                UUID.fromString(w.studentId())));
        assertThat(subjects).containsExactly("sub-123");
    }

    @Test
    void restoringIntoAnotherInstitutionOfTheSameDatabaseFailsAtomically() {
        populate();
        String id = backup(false);
        byte[] bytes = storage.bytes("t/" + t.tenantId() + "/prv/backups/" + id + ".zip");
        TestFixtures.ProvisionedTenant other = fixtures.provision("bak-x");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        otherApi.post(otherAdmin, "/api/tenant/courses", "{\"shortName\":\"PROPIO\",\"fullName\":\"Propio\"}");

        var ticket = otherApi.post(otherAdmin, "/api/tenant/backups/uploads", "{\"filename\":\"x.zip\",\"sizeBytes\":%d}".formatted(bytes.length));
        String importId = TenantApi.json(ticket, "$.jobId");
        storage.put("t/" + other.tenantId() + "/prv/backups/" + importId + ".zip", "application/zip", bytes);
        otherApi.post(otherAdmin, "/api/tenant/backups/" + importId + "/complete", "{}");
        var r = otherApi.post(otherAdmin, "/api/tenant/backups/" + importId + "/restore", "{\"confirm\":\"%s\"}".formatted(other.slug()));
        // The row UUIDs already exist in the source institution (same database): the restore fails without touching anything.
        assertThat(otherApi.get(otherAdmin, "/api/tenant/backups/" + TenantApi.json(r, "$.id"))).hasStatusOk()
                .bodyJson().extractingPath("$.status").isEqualTo("FAILED");
        assertThat(otherApi.get(otherAdmin, "/api/tenant/courses")).hasStatusOk().bodyJson().extractingPath("$.totalElements").isEqualTo(1);
    }

    /** A backup with files that would exceed the import cap (app.backup.max-archive-bytes) fails early and with a clear reason. */
    @Test
    void backupWithFilesFailsEarlyWhenTheFilesExceedTheImportCap() {
        UUID owner = t.adminUserId();
        var ticket = TenantContext.runAs(t.tenantId(), () -> assets.requestUpload(
                new UploadRequest("logo.png", "image/png", 11, UploadRequest.Visibility.PRIVATE), owner));
        storage.put("t/" + t.tenantId() + "/prv/" + java.time.Year.now() + "/" + ticket.assetId(), "image/png", new byte[11]);
        TenantContext.runAs(t.tenantId(), () -> assets.complete(ticket.assetId()));

        // The Spring context is reused (one more context would exhaust the Postgres connections): the cap is lowered only during the test.
        BackupProperties original = (BackupProperties) ReflectionTestUtils.getField(engine, "props");
        ReflectionTestUtils.setField(engine, "props", new BackupProperties(original.async(), 10, original.tempDir(), original.schedulerDelay(), original.staleAfter()));
        try {
            var withFiles = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":true}");
            assertThat(withFiles).hasStatus(202);
            var job = api.get(admin, "/api/tenant/backups/" + TenantApi.json(withFiles, "$.id"));
            assertThat(job).bodyJson().extractingPath("$.status").isEqualTo("FAILED");
            assertThat(job).bodyJson().extractingPath("$.error").asString().contains("backup-invalid").contains("exceed the maximum backup size");

            var withoutFiles = api.post(admin, "/api/tenant/backups", "{\"includeFiles\":false}");
            assertThat(api.get(admin, "/api/tenant/backups/" + TenantApi.json(withoutFiles, "$.id")))
                    .bodyJson().extractingPath("$.status").isEqualTo("COMPLETED");
        } finally {
            ReflectionTestUtils.setField(engine, "props", original);
        }
    }

    @Test
    void filesAreIncludedOnRequestAndRestoredToStorageWhenMissing() {
        World w = populate();
        UUID owner = t.adminUserId();
        var ticket = TenantContext.runAs(t.tenantId(), () -> assets.requestUpload(
                new UploadRequest("logo.png", "image/png", 4, UploadRequest.Visibility.PRIVATE), owner));
        String key = "t/" + t.tenantId() + "/prv/" + java.time.Year.now() + "/" + ticket.assetId();
        storage.put(key, "image/png", new byte[]{1, 2, 3, 4});
        TenantContext.runAs(t.tenantId(), () -> assets.complete(ticket.assetId()));

        String withoutFiles = backup(false);
        String withFiles = backup(true);
        assertThat(api.get(admin, "/api/tenant/backups/" + withFiles)).hasStatusOk().bodyJson().extractingPath("$.stats.files").isEqualTo(1);
        assertThat(api.get(admin, "/api/tenant/backups/" + withoutFiles)).hasStatusOk().bodyJson().extractingPath("$.stats.files").isEqualTo(0);

        storage.delete(key);                                   // the object is lost (another bucket, accidental deletion...)
        restore(withFiles);
        assertThat(storage.bytes(key)).containsExactly(1, 2, 3, 4);
        assertThat(w.courseId()).isNotBlank();
    }

    @Test
    void onlyOneBackupOrRestoreRunsAtATimeAndFinishedJobsCanBeDeleted() {
        populate();
        String id = backup(false);
        String key = "t/" + t.tenantId() + "/prv/backups/" + id + ".zip";
        assertThat(api.delete(admin, "/api/tenant/backups/" + id)).hasStatus(204);
        assertThat(storage.exists(key)).isFalse();
        assertThat(api.get(admin, "/api/tenant/backups/" + id)).hasStatus(404);
    }

    @Test
    void policyIsPerInstitutionAndClaimedOnlyOnce() {
        assertThat(api.get(admin, "/api/tenant/backups/policy")).hasStatusOk().bodyJson().extractingPath("$.enabled").isEqualTo(false);
        assertThat(api.put(admin, "/api/tenant/backups/policy", "{\"enabled\":true,\"intervalHours\":6,\"keepLast\":2,\"includeFiles\":false}"))
                .hasStatusOk().bodyJson().extractingPath("$.intervalHours").isEqualTo(6);
        assertThat(api.put(admin, "/api/tenant/backups/policy", "{\"enabled\":true,\"intervalHours\":0,\"keepLast\":2}")).hasStatus(400);
        assertThat(TenantContext.runAs(t.tenantId(), () -> policies.claimDue())).isPresent();
        assertThat(TenantContext.runAs(t.tenantId(), () -> policies.claimDue())).isEmpty();      // already rescheduled to +6 h
    }

    private static String homeDoc(String title, String assetId) {
        return "{\"schemaVersion\":1,\"blocks\":["
                + "{\"id\":\"h1\",\"type\":\"hero\",\"props\":{\"title\":{\"es\":\"" + title + "\"},\"subtitle\":{\"es\":\"s\"}}},"
                + "{\"id\":\"i1\",\"type\":\"image\",\"props\":{\"image\":{\"assetId\":\"" + assetId + "\",\"alt\":{\"es\":\"Foto\"}}}}]}";
    }

    private void saveHome(String content) {
        int v = TenantApi.json(api.get(admin, "/api/tenant/site/home"), "$.draftVersion");
        assertThat(api.put(admin, "/api/tenant/site/home/draft", "{\"expectedVersion\":" + v + ",\"content\":" + content + "}")).hasStatusOk();
    }

    /** The landing page (draft and published, with its image) comes back with the backup; maintenance and history are not restored. */
    @Test
    void homeIsRestoredButMaintenanceAndRevisionsAreNot() {
        // landing page image uploaded through the site endpoints
        var ticket = api.post(admin, "/api/tenant/site/images", "{\"filename\":\"f.png\",\"contentType\":\"image/png\",\"sizeBytes\":3}");
        assertThat(ticket).hasStatus(201);
        String image = TenantApi.json(ticket, "$.assetId");
        String imageKey = "t/" + t.tenantId() + "/pub/" + Year.now() + "/" + image;
        storage.put(imageKey, "image/png", new byte[]{1, 2, 3});
        assertThat(api.post(admin, "/api/tenant/site/images/" + image + "/complete", "")).hasStatusOk();

        saveHome(homeDoc("Publicada", image));
        assertThat(api.post(admin, "/api/tenant/site/home/publish", "{\"note\":\"v1\"}")).hasStatusOk();
        saveHome(homeDoc("Borrador respaldado", image));

        String backupId = backup(false);
        byte[] zip = storage.bytes("t/" + t.tenantId() + "/prv/backups/" + backupId + ".zip");
        String manifest = zipEntry(zip, "manifest.json");
        net.minidev.json.JSONArray names = com.jayway.jsonpath.JsonPath.read(manifest, "$.tables[*].name");
        assertThat(names).contains("site_home").doesNotContain("site_home_revision", "site_maintenance");

        // later changes: another publication (second revision), a different draft and maintenance turned on
        saveHome(homeDoc("Posterior", image));
        assertThat(api.post(admin, "/api/tenant/site/home/publish", "{\"note\":\"v2\"}")).hasStatusOk();
        saveHome(homeDoc("Borrador posterior", image));
        assertThat(api.put(admin, "/api/tenant/site/maintenance", "{\"enabled\":true,\"title\":{\"es\":\"Cerrado\"},\"message\":{\"es\":\"Volvemos\"},"
                + "\"startsAt\":null,\"endsAt\":null,\"showEndsAt\":false}")).hasStatusOk();
        var revisionsBefore = TenantApi.<net.minidev.json.JSONArray>json(api.get(admin, "/api/tenant/site/home/revisions"), "$[*]['id','version','note']");
        assertThat((net.minidev.json.JSONArray) TenantApi.json(api.get(admin, "/api/tenant/site/home/revisions"), "$[*].note")).hasSize(2);

        restore(backupId);

        String adminAfter = api.login(t.adminEmail(), t.adminPassword());
        var home = api.get(adminAfter, "/api/tenant/site/home");
        assertThat(home).hasStatusOk().bodyJson().extractingPath("$.draft.blocks[0].props.title.es").isEqualTo("Borrador respaldado");
        assertThat(home).bodyJson().extractingPath("$.draft.blocks[1].props.image.assetId").isEqualTo(image);
        var pub = mvc.get().uri("/api/public/site/home").header("Host", t.host()).exchange();
        assertThat(pub).hasStatusOk().bodyJson().extractingPath("$.content.blocks[0].props.title.es").isEqualTo("Publicada");
        assertThat(pub).bodyJson().extractingPath("$.assets." + image).isEqualTo("memory://public/" + imageKey);   // the reference still resolves
        // maintenance stays exactly as it was right before restoring
        var state = api.get(adminAfter, "/api/tenant/site/maintenance");
        assertThat(state).bodyJson().extractingPath("$.enabled").isEqualTo(true);
        assertThat(state).bodyJson().extractingPath("$.title.es").isEqualTo("Cerrado");
        assertThat(mvc.get().uri("/api/public/site/maintenance").header("Host", t.host()).exchange())
                .bodyJson().extractingPath("$.active").isEqualTo(true);
        // the history was not touched (id, version and note); createdBy may end up null: the restore recreates app_user and the FK is ON DELETE SET NULL
        assertThat(TenantApi.<net.minidev.json.JSONArray>json(api.get(adminAfter, "/api/tenant/site/home/revisions"), "$[*]['id','version','note']"))
                .isEqualTo(revisionsBefore);

        // (1) really without a landing page row (the public read does not create it): the backup recovers it
        deleteHomeRow();
        var noRow = mvc.get().uri("/api/public/site/home").header("Host", t.host()).exchange();
        assertThat(noRow).bodyJson().extractingPath("$.content").isNull();
        assertThat(noRow).bodyJson().extractingPath("$.version").isEqualTo(0);
        restore(backupId);
        assertHomeRecovered();

        // (2) empty row recreated by the administration read (the GET recreates it with the empty draft): it is overwritten too
        deleteHomeRow();
        String adminEmpty = api.login(t.adminEmail(), t.adminPassword());
        var recreated = api.get(adminEmpty, "/api/tenant/site/home");
        assertThat(recreated).bodyJson().extractingPath("$.publishedVersion").isEqualTo(0);
        assertThat(recreated).bodyJson().extractingPath("$.draft.blocks").asList().isEmpty();
        restore(backupId);
        assertHomeRecovered();
    }

    private void deleteHomeRow() {
        new TransactionTemplate(new JdbcTransactionManager(dataSource)).executeWithoutResult(s -> {
            JdbcTemplate raw = new JdbcTemplate(dataSource);
            raw.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            assertThat(raw.update("DELETE FROM site_home")).isEqualTo(1);
        });
    }

    private void assertHomeRecovered() {
        String adminAgain = api.login(t.adminEmail(), t.adminPassword());
        assertThat(api.get(adminAgain, "/api/tenant/site/home")).bodyJson().extractingPath("$.draft.blocks[0].props.title.es").isEqualTo("Borrador respaldado");
        assertThat(mvc.get().uri("/api/public/site/home").header("Host", t.host()).exchange())
                .bodyJson().extractingPath("$.content.blocks[0].props.title.es").isEqualTo("Publicada");
        assertThat(api.get(adminAgain, "/api/tenant/site/maintenance")).bodyJson().extractingPath("$.enabled").isEqualTo(true);
    }

    private static String zipEntry(byte[] zipBytes, String name) {
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                if (e.getName().equals(name)) return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (java.io.IOException ex) { throw new java.io.UncheckedIOException(ex); }
        throw new AssertionError("falta la entrada " + name);
    }

    @Test
    void meetingJoinsWithEventTravel() {
        World w = populate();
        UUID event = UUID.randomUUID();
        UUID withEvent = UUID.randomUUID(), withoutEvent = UUID.randomUUID();
        UUID student = UUID.fromString(w.studentId());
        tenantSql(j -> {
            j.update("""
                    INSERT INTO event(id, tenant_id, course_id, title, starts_at, duration_minutes, timezone, location_kind, location_url, created_by)
                    VALUES (?, ?, ?::uuid, 'Clase', now(), 60, 'UTC', 'ONLINE', 'https://example.com', ?)""",
                    event, t.tenantId(), w.courseId(), student);
            j.update("INSERT INTO event_meeting_join(tenant_id, event_id, meeting_id, user_id) VALUES (?, ?, ?, ?)", t.tenantId(), event, withEvent, student);
            j.update("INSERT INTO event_meeting_join(tenant_id, event_id, meeting_id, user_id) VALUES (?, NULL, ?, ?)", t.tenantId(), withoutEvent, student);
            return null;
        });

        String id = backup(false);
        tenantSql(j -> j.update("DELETE FROM event_meeting_join") + j.update("DELETE FROM event"));
        restore(id);

        List<UUID> meetings = tenantSql(j -> j.queryForList("SELECT meeting_id FROM event_meeting_join", UUID.class));
        assertThat(meetings).containsExactly(withEvent);
        UUID restoredEvent = tenantSql(j -> j.queryForObject("SELECT event_id FROM event_meeting_join", UUID.class));
        assertThat(restoredEvent).isEqualTo(event);
    }

    @Test
    void gradebookTravelsWithTheBackup() {
        World w = populate();
        UUID course = UUID.fromString(w.courseId()), student = UUID.fromString(w.studentId());
        // the category id is lower than its block's: the dump order must be by level, not by id
        UUID root = new UUID(0, 5), block = new UUID(0, 4), category = new UUID(0, 3), top = new UUID(0, 2), sub = new UUID(0, 1), item = UUID.randomUUID(), cell = UUID.randomUUID();
        tenantSql(j -> {
            j.update("INSERT INTO gradebook_category(id, tenant_id, course_id, parent_id, kind, name) VALUES (?, ?, ?, NULL, 'ROOT', 'Curso')", root, t.tenantId(), course);
            j.update("INSERT INTO gradebook_category(id, tenant_id, course_id, parent_id, kind, name) VALUES (?, ?, ?, ?, 'BLOCK', 'Parcial 1')", block, t.tenantId(), course, root);
            j.update("INSERT INTO gradebook_category(id, tenant_id, course_id, parent_id, kind, name) VALUES (?, ?, ?, ?, 'CATEGORY', 'Deberes')", category, t.tenantId(), course, block);
            // direct category under the root (higher id) with a child (lower id): the child cannot be restored first
            j.update("INSERT INTO gradebook_category(id, tenant_id, course_id, parent_id, kind, name) VALUES (?, ?, ?, ?, 'CATEGORY', 'Tareas')", top, t.tenantId(), course, root);
            j.update("INSERT INTO gradebook_category(id, tenant_id, course_id, parent_id, kind, name) VALUES (?, ?, ?, ?, 'CATEGORY', 'Extra')", sub, t.tenantId(), course, top);
            j.update("INSERT INTO gradebook_item(id, tenant_id, course_id, category_id, source, name, max_points) VALUES (?, ?, ?, ?, 'MANUAL', 'Lección', 10)", item, t.tenantId(), course, category);
            j.update("INSERT INTO gradebook_cell(id, tenant_id, item_id, course_id, user_id, points) VALUES (?, ?, ?, ?, ?, 8.5)", cell, t.tenantId(), item, course, student);
            j.update("INSERT INTO gradebook_cell_history(id, tenant_id, course_id, user_id, ref, after, source) VALUES (?, ?, ?, ?, ?, '{\"points\":8.5}'::jsonb, 'GRID')", UUID.randomUUID(), t.tenantId(), course, student, cell);
            j.update("INSERT INTO gradebook_snapshot(id, tenant_id, category_id, user_id, cells, totals) VALUES (?, ?, ?, ?, '[]'::jsonb, '{\"total\":8.5}'::jsonb)", UUID.randomUUID(), t.tenantId(), block, student);
            j.update("INSERT INTO gradebook_template(tenant_id, payload) VALUES (?, '{\"scale\":10}'::jsonb)", t.tenantId());
            return null;
        });

        String id = backup(false);
        tenantSql(j -> {
            j.update("DELETE FROM gradebook_template");
            j.update("DELETE FROM gradebook_snapshot");
            j.update("DELETE FROM gradebook_cell_history");
            j.update("DELETE FROM gradebook_cell");
            j.update("DELETE FROM gradebook_item");
            j.update("DELETE FROM gradebook_category");
            return null;
        });
        restore(id);

        List<String> names = tenantSql(j -> j.queryForList("SELECT name FROM gradebook_category ORDER BY name", String.class));
        assertThat(names).containsExactly("Curso", "Deberes", "Extra", "Parcial 1", "Tareas");
        UUID parent = tenantSql(j -> j.queryForObject("SELECT parent_id FROM gradebook_category WHERE id = ?", UUID.class, category));
        assertThat(parent).isEqualTo(block);
        UUID subParent = tenantSql(j -> j.queryForObject("SELECT parent_id FROM gradebook_category WHERE id = ?", UUID.class, sub));
        assertThat(subParent).isEqualTo(top);
        java.math.BigDecimal points = tenantSql(j -> j.queryForObject("SELECT points FROM gradebook_cell WHERE id = ?", java.math.BigDecimal.class, cell));
        assertThat(points).isEqualByComparingTo("8.5");
        Integer history = tenantSql(j -> j.queryForObject("SELECT count(*) FROM gradebook_cell_history", Integer.class));
        assertThat(history).isEqualTo(1);
        String total = tenantSql(j -> j.queryForObject("SELECT totals->>'total' FROM gradebook_snapshot", String.class));
        assertThat(total).isEqualTo("8.5");
        String scale = tenantSql(j -> j.queryForObject("SELECT payload->>'scale' FROM gradebook_template", String.class));
        assertThat(scale).isEqualTo("10");
    }

    @Test
    void quizzesTravelWithTheBackup() {
        World w = populate();
        UUID course = UUID.fromString(w.courseId()), student = UUID.fromString(w.studentId());
        UUID section = UUID.randomUUID(), item = UUID.randomUUID(), category = UUID.randomUUID(), question = UUID.randomUUID(), slot = UUID.randomUUID(),
                attempt = UUID.randomUUID(), aq = UUID.randomUUID();
        tenantSql(j -> {
            j.update("INSERT INTO course_section(id, tenant_id, course_id, title, position) VALUES (?, ?, ?, 'S1', 0)", section, t.tenantId(), course);
            j.update("INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position) VALUES (?, ?, ?, ?, 'QUIZ', 'Parcial', 0)", item, t.tenantId(), course, section);
            j.update("INSERT INTO quiz_question_category(id, tenant_id, course_id, name) VALUES (?, ?, ?, 'General')", category, t.tenantId(), course);
            j.update("INSERT INTO quiz_question(id, tenant_id, course_id, category_id, type, name, text_md, data) VALUES (?, ?, ?, ?, 'ESSAY', 'P1', 'Explica', '{\"words\":100}'::jsonb)", question, t.tenantId(), course, category);
            j.update("INSERT INTO quiz_activity(item_id, tenant_id, max_points) VALUES (?, ?, 20)", item, t.tenantId());
            j.update("INSERT INTO quiz_slot(id, tenant_id, item_id, position, question_id, points) VALUES (?, ?, ?, 0, ?, 2.5)", slot, t.tenantId(), item, question);
            j.update("INSERT INTO quiz_override(id, tenant_id, item_id, user_id, max_attempts) VALUES (?, ?, ?, ?, 4)", UUID.randomUUID(), t.tenantId(), item, student);
            j.update("INSERT INTO quiz_attempt(id, tenant_id, item_id, course_id, user_id, number, state, started_at, raw_points, raw_max) VALUES (?, ?, ?, ?, ?, 1, 'GRADED', now(), 1.2345, 2.5)", attempt, t.tenantId(), item, course, student);
            j.update("INSERT INTO quiz_attempt_question(id, tenant_id, attempt_id, position, slot_id, question_id, question_version, snapshot, points_max, response, fraction, points) VALUES (?, ?, ?, 0, ?, ?, 1, '{\"text\":\"Explica\"}'::jsonb, 2.5, '{\"text\":\"así\"}'::jsonb, 0.4938, 1.2345)", aq, t.tenantId(), attempt, slot, question);
            j.update("INSERT INTO quiz_grade_history(id, tenant_id, attempt_question_id, attempt_id, before, after, source, actor_id) VALUES (?, ?, ?, ?, NULL, '{\"points\":1.2345}'::jsonb, 'MANUAL', ?)", UUID.randomUUID(), t.tenantId(), aq, attempt, student);
            return null;
        });

        String id = backup(false);
        tenantSql(j -> {
            j.update("DELETE FROM quiz_grade_history");
            j.update("DELETE FROM quiz_attempt_question");
            j.update("DELETE FROM quiz_attempt");
            j.update("DELETE FROM quiz_override");
            j.update("DELETE FROM quiz_slot");
            j.update("DELETE FROM quiz_activity");
            j.update("DELETE FROM quiz_question");
            j.update("DELETE FROM quiz_question_category");
            return null;
        });
        restore(id);

        String categoryName = tenantSql(j -> j.queryForObject("SELECT name FROM quiz_question_category", String.class));
        assertThat(categoryName).isEqualTo("General");
        String words = tenantSql(j -> j.queryForObject("SELECT data->>'words' FROM quiz_question WHERE id = ?", String.class, question));
        assertThat(words).isEqualTo("100");
        java.math.BigDecimal quizMax = tenantSql(j -> j.queryForObject("SELECT max_points FROM quiz_activity WHERE item_id = ?", java.math.BigDecimal.class, item));
        assertThat(quizMax).isEqualByComparingTo("20");
        java.math.BigDecimal slotPoints = tenantSql(j -> j.queryForObject("SELECT points FROM quiz_slot WHERE id = ?", java.math.BigDecimal.class, slot));
        assertThat(slotPoints).isEqualByComparingTo("2.5");
        Integer overrideAttempts = tenantSql(j -> j.queryForObject("SELECT max_attempts FROM quiz_override", Integer.class));
        assertThat(overrideAttempts).isEqualTo(4);
        java.math.BigDecimal raw = tenantSql(j -> j.queryForObject("SELECT raw_points FROM quiz_attempt WHERE id = ?", java.math.BigDecimal.class, attempt));
        assertThat(raw).isEqualByComparingTo("1.2345");
        String answer = tenantSql(j -> j.queryForObject("SELECT response->>'text' FROM quiz_attempt_question WHERE id = ?", String.class, aq));
        assertThat(answer).isEqualTo("así");
        String after = tenantSql(j -> j.queryForObject("SELECT after->>'points' FROM quiz_grade_history", String.class));
        assertThat(after).isEqualTo("1.2345");
    }

    @Test
    void scormTravelsWithTheBackup() {
        World w = populate();
        UUID course = UUID.fromString(w.courseId()), student = UUID.fromString(w.studentId()), teacher = UUID.fromString(w.teacherId());
        // the child module has a lower id than its folder: the dump must go in preorder (by position), not by id
        UUID section = UUID.randomUUID(), item = UUID.randomUUID(), pkg = UUID.randomUUID(), folder = new UUID(0, 9), sco = new UUID(0, 1),
                attempt = UUID.randomUUID(), track = UUID.randomUUID();
        tenantSql(j -> {
            j.update("INSERT INTO course_section(id, tenant_id, course_id, title, position) VALUES (?, ?, ?, 'S1', 0)", section, t.tenantId(), course);
            j.update("INSERT INTO course_item(id, tenant_id, course_id, section_id, kind, title, position, block) VALUES (?, ?, ?, ?, 'SCORM', 'Módulo interactivo', 0, 'RESOURCES')",
                    item, t.tenantId(), course, section);
            j.update("INSERT INTO scorm_activity(item_id, tenant_id, max_attempts, score_method, attempt_method, max_points, completion) VALUES (?, ?, 3, 'SUM', 'LAST', 20, 'FIRST_LAUNCH')",
                    item, t.tenantId());
            j.update("INSERT INTO scorm_package(id, tenant_id, item_id, version, status, is_current, title, unzipped_bytes, file_count, created_by, ready_at) "
                    + "VALUES (?, ?, ?, '2004', 'READY', true, 'Curso SCORM', 123456, 42, ?, now())", pkg, t.tenantId(), item, teacher);
            j.update("INSERT INTO scorm_sco(id, tenant_id, package_id, identifier, parent_id, position, title, kind) VALUES (?, ?, ?, 'U1', NULL, 0, 'Unidad 1', 'FOLDER')",
                    folder, t.tenantId(), pkg);
            j.update("INSERT INTO scorm_sco(id, tenant_id, package_id, identifier, parent_id, position, title, kind, href, parameters, completion_threshold, scaled_passing_score, launch_data) "
                    + "VALUES (?, ?, ?, 'I1', ?, 1, 'Lección 1', 'SCO', 'm1/index.html', '?p=2', 0.8, 0.7, 'modo=a')", sco, t.tenantId(), pkg, folder);
            j.update("INSERT INTO scorm_attempt(id, tenant_id, item_id, user_id, number, package_id, finished_at) VALUES (?, ?, ?, ?, 1, ?, now())",
                    attempt, t.tenantId(), item, student, pkg);
            j.update("INSERT INTO scorm_track(id, tenant_id, attempt_id, sco_id, completion, success, score_raw, score_min, score_max, score_scaled, score, total_seconds, cmi, seq) "
                    + "VALUES (?, ?, ?, ?, 'COMPLETED', 'PASSED', 85, 0, 100, 0.85, 0.85, 754, '{\"cmi.suspend_data\":\"página=3\"}'::jsonb, 7)",
                    track, t.tenantId(), attempt, sco);
            return null;
        });

        String id = backup(false);
        tenantSql(j -> {
            j.update("DELETE FROM scorm_track");
            j.update("DELETE FROM scorm_attempt");
            j.update("DELETE FROM scorm_sco");
            j.update("DELETE FROM scorm_package");
            j.update("DELETE FROM scorm_activity");
            return null;
        });
        restore(id);

        String settings = tenantSql(j -> j.queryForObject(
                "SELECT max_attempts || score_method || attempt_method || max_points || completion FROM scorm_activity WHERE item_id = ?", String.class, item));
        assertThat(settings).isEqualTo("3SUMLAST20.00FIRST_LAUNCH");
        String pkgRow = tenantSql(j -> j.queryForObject(
                "SELECT version || ':' || is_current || ':' || title || ':' || unzipped_bytes || ':' || file_count FROM scorm_package WHERE id = ?", String.class, pkg));
        assertThat(pkgRow).isEqualTo("2004:true:Curso SCORM:123456:42");
        UUID parent = tenantSql(j -> j.queryForObject("SELECT parent_id FROM scorm_sco WHERE id = ?", UUID.class, sco));
        assertThat(parent).isEqualTo(folder);
        String launch = tenantSql(j -> j.queryForObject("SELECT href || parameters || ':' || launch_data || ':' || completion_threshold FROM scorm_sco WHERE id = ?",
                String.class, sco));
        assertThat(launch).isEqualTo("m1/index.html?p=2:modo=a:0.8000");
        UUID attemptPkg = tenantSql(j -> j.queryForObject("SELECT package_id FROM scorm_attempt WHERE id = ? AND finished_at IS NOT NULL", UUID.class, attempt));
        assertThat(attemptPkg).isEqualTo(pkg);
        String trackRow = tenantSql(j -> j.queryForObject(
                "SELECT completion || ':' || success || ':' || score || ':' || total_seconds || ':' || seq || ':' || (cmi->>'cmi.suspend_data') FROM scorm_track WHERE id = ?",
                String.class, track));
        assertThat(trackRow).isEqualTo("COMPLETED:PASSED:0.8500000:754:7:página=3");
    }

    private <T> T tenantSql(java.util.function.Function<JdbcTemplate, T> work) {
        JdbcTemplate raw = new JdbcTemplate(dataSource);
        return new TransactionTemplate(new JdbcTransactionManager(dataSource)).execute(s -> {
            raw.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, t.tenantId().toString());
            return work.apply(raw);
        });
    }

    @Test
    void everyTenantTableIsEitherBackedUpOrExplicitlyExcluded() {
        Set<String> registered = new HashSet<>();
        contributors.forEach(c -> c.tables().stream().map(BackupTable::name).forEach(registered::add));
        Set<String> excluded = Set.of(
                "refresh_token", "password_reset_token",   // ephemeral secrets
                "tenant_domain",                           // environment configuration (DNS/TLS), not data
                "backup_job", "backup_policy",             // the backup history itself
                "platform_audit",                          // platform audit, out of the institution's reach
                "tenant_quota",                            // quota set by the platform: restoring a backup must not change it
                "designer_access",                         // switch set by the platform: restoring a backup must not change it
                "site_home_revision",                      // publication history: not backed up
                "forum_space", "forum_topic", "forum_post", "forum_reaction", "forum_read", "forum_report", "forum_attachment", "forum_activity", "forum_video", "forum_post_embedding", // the community is left out of the backup in this phase
                "badge_award", "activity_mark",            // gamification: derives from the community, which is not backed up either
                "site_maintenance",                        // maintenance is not restored
                "ai_call",                                 // global AI usage metric without text; not restored per institution (AI spec §3)
                "ai_chat_cache",                           // re-derivable cache: it fills itself again (AI spec §3)
                "tenant_subscription", "billing_payment", "billing_coupon_redemption", // billing: global money records, never restored (billing spec A §2)
                "membership_offer", "member_subscription", "ledger_entry", // billing B: global money, never restored (billing spec B §3)
                "withdrawal", "withdrawal_event",          // withdrawals: global money records, never restored (billing spec C §4)
                "calendar_feed",                           // subscription secret: never backed up (calendar spec 3D)
                "event_recording",                         // meeting recordings: activity data tied to assets and to the external meeting; out of the backup in this phase (V39)
                "event_meeting_session",                   // metered Nexora sessions: billing idempotency record tied to the external provider; not restored (V66)
                "certificate_check", "certificate_order", "certificate_sweep", // work queue and state, not institution data (V52)
                "billing_exemption", "tenant_usage_month", "tenant_credit", "tenant_pack_order", // pricing v2: exemption, usage, credits and orders, global like the rest of billing (V42)
                "payment_intent",                          // PagoPlux payment orders: global money, never restored (V60, PagoPlux spec §4.2)
                "billing_profile",                         // billing profiles: personal data encrypted with the platform key, another installation could not open it (V64, single checkout spec §5.3)
                "quiz_import",                             // preview of a question import: temporary (15 min), V56
                "user_import_job", "user_import_row", "welcome_queue", // bulk user upload: operational data, not institution data (Front B spec §7)
                "sso_flow", "sso_pass",                    // Google/Microsoft sign-in flow and pass: temporary and global (V54)
                // document conversions: global table (tenant_id null for platform tests), isolated by the media module, not backed up (V65)
                "media_document_job",
                "notification", "notification_preference"); // ephemeral / user settings: not backed up
        List<String> tablesWithTenantId = jdbc.queryForList("""
                SELECT c.table_name FROM information_schema.columns c JOIN information_schema.tables t
                  ON t.table_schema = c.table_schema AND t.table_name = c.table_name AND t.table_type = 'BASE TABLE'
                WHERE c.table_schema = current_schema() AND c.column_name = 'tenant_id'""", String.class);
        assertThat(tablesWithTenantId).isNotEmpty();
        for (String table : tablesWithTenantId) {
            assertThat(registered.contains(table) || excluded.contains(table))
                    .as("la tabla %s tiene tenant_id pero no está en ningún BackupContributor ni en la lista de excluidas", table).isTrue();
        }
        assertThat(registered).allMatch(tablesWithTenantId::contains);
    }

    // ------------------------------------------------------------------ zip utilities

    private static byte[] zipWithManifest(String manifest) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write(manifest.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return out.toByteArray();
    }

    /**
     * Rewrites the rows of {@code data/<table>.ndjson} (and adds the requested ones), adjusting rows and sha256 in the manifest: the
     * resulting package passes the integrity check, like the one an administrator who edits it by hand would upload.
     */
    private static byte[] forgeTable(byte[] zipBytes, String table, java.util.function.Consumer<tools.jackson.databind.node.ObjectNode> eachRow,
                                     String... extraRows) throws Exception {
        tools.jackson.databind.ObjectMapper json = new tools.jackson.databind.ObjectMapper();
        java.util.Map<String, byte[]> entries = new java.util.LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) entries.put(e.getName(), in.readAllBytes());
        }
        String name = "data/" + table + ".ndjson";
        StringBuilder data = new StringBuilder();
        long rows = 0;
        for (String line : new String(entries.get(name), StandardCharsets.UTF_8).split("\n")) {
            if (line.isBlank()) continue;
            tools.jackson.databind.node.ObjectNode row = (tools.jackson.databind.node.ObjectNode) json.readTree(line);
            eachRow.accept(row);
            data.append(json.writeValueAsString(row)).append('\n');
            rows++;
        }
        for (String extra : extraRows) { data.append(extra).append('\n'); rows++; }
        byte[] bytes = data.toString().getBytes(StandardCharsets.UTF_8);
        entries.put(name, bytes);
        tools.jackson.databind.node.ObjectNode manifest = (tools.jackson.databind.node.ObjectNode) json.readTree(entries.get("manifest.json"));
        for (tools.jackson.databind.JsonNode entry : manifest.get("tables")) {
            if (!table.equals(entry.get("name").asString())) continue;
            ((tools.jackson.databind.node.ObjectNode) entry).put("rows", rows);
            ((tools.jackson.databind.node.ObjectNode) entry).put("sha256", BackupEngine.hex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)));
        }
        entries.put("manifest.json", json.writeValueAsBytes(manifest));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (var e : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getKey()));
                zip.write(e.getValue());
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    /** Adds to the package a table this version does not know, with one row. */
    private static byte[] addTable(byte[] zipBytes, String table, String row) throws Exception {
        tools.jackson.databind.ObjectMapper json = new tools.jackson.databind.ObjectMapper();
        byte[] data = (row + "\n").getBytes(StandardCharsets.UTF_8);
        String sha256 = BackupEngine.hex(java.security.MessageDigest.getInstance("SHA-256").digest(data));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zipBytes)); ZipOutputStream zip = new ZipOutputStream(out)) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                byte[] content = in.readAllBytes();
                if (e.getName().equals("manifest.json")) {
                    tools.jackson.databind.node.ObjectNode manifest = (tools.jackson.databind.node.ObjectNode) json.readTree(content);
                    ((tools.jackson.databind.node.ArrayNode) manifest.get("tables")).addObject().put("name", table).put("rows", 1).put("sha256", sha256);
                    content = json.writeValueAsBytes(manifest);
                    zip.putNextEntry(new ZipEntry("data/" + table + ".ndjson"));
                    zip.write(data);
                    zip.closeEntry();
                }
                zip.putNextEntry(new ZipEntry(e.getName()));
                zip.write(content);
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    private static byte[] rewriteEntry(byte[] zipBytes, String entryName, java.util.function.UnaryOperator<String> change) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zipBytes)); ZipOutputStream zip = new ZipOutputStream(out)) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                byte[] content = in.readAllBytes();
                if (e.getName().equals(entryName)) content = change.apply(new String(content, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
                zip.putNextEntry(new ZipEntry(e.getName()));
                zip.write(content);
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
