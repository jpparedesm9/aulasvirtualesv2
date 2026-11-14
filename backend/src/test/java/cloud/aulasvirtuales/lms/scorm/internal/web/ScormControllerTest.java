package cloud.aulasvirtuales.lms.scorm.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.scorm.ScormFixtures;
import cloud.aulasvirtuales.lms.scorm.ScormTestZips;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * Crear y configurar la actividad SCORM y subir o reemplazar su paquete (personal del curso): valores por defecto, validación,
 * disponibilidad, vigente y reemplazo, permisos y curso de solo lectura.
 */
class ScormControllerTest extends ScormFixtures {

    private String status(String itemId) {
        return tenantQuery(String.class, "SELECT status FROM course_item WHERE id = ?::uuid", itemId);
    }

    private String block(String itemId) {
        return tenantQuery(String.class, "SELECT block FROM course_item WHERE id = ?::uuid", itemId);
    }

    private int count(String sql, Object... args) { return tenantQuery(Integer.class, sql, args); }

    @AfterEach
    void clearStorageHooks() {
        storage.onNextHead(null);
    }

    private void fileBytesLimit(long bytes) {
        tenantSql(j -> j.update("""
                INSERT INTO tenant_quota(tenant_id, file_bytes_limit, max_file_bytes) VALUES (?, ?, NULL)
                ON CONFLICT (tenant_id) DO UPDATE SET file_bytes_limit = EXCLUDED.file_bytes_limit""", t.tenantId(), bytes));
    }

    private void maxFileBytes(long bytes) {
        tenantSql(j -> j.update("""
                INSERT INTO tenant_quota(tenant_id, file_bytes_limit, max_file_bytes) VALUES (?, NULL, ?)
                ON CONFLICT (tenant_id) DO UPDATE SET max_file_bytes = EXCLUDED.max_file_bytes""", t.tenantId(), bytes));
    }

    // ------------------------------------------------------------------ crear

    @Test
    void createLeavesADraftInResourcesByDefault() {
        String id = newScorm("Inducción");
        assertThat(status(id)).isEqualTo("DRAFT");
        assertThat(block(id)).isEqualTo("RESOURCES");
        assertThat(tenantQuery(String.class, "SELECT kind FROM course_item WHERE id = ?::uuid", id)).isEqualTo("SCORM");
        assertThat(count("SELECT count(*) FROM scorm_activity WHERE item_id = ?::uuid", id)).isEqualTo(1);

        var other = api.post(teacher, scorms(courseId) + "/sections/" + section(courseId), "{\"title\":\"S\",\"block\":\"ACTIVITIES\"}");
        assertThat(other).hasStatus(201);
        assertThat(block(TenantApi.json(other, "$.itemId"))).isEqualTo("ACTIVITIES");

        String s = section(courseId);
        assertInvalid(api.post(teacher, scorms(courseId) + "/sections/" + s, "{\"title\":\"  \"}"), "title", "length");
        assertInvalid(api.post(teacher, scorms(courseId) + "/sections/" + s, "{\"title\":\"" + "x".repeat(256) + "\"}"), "title", "length");
        assertInvalid(api.post(teacher, scorms(courseId) + "/sections/" + s, "{\"title\":\"S\",\"block\":\"NOPE\"}"), "block", "invalid");
        String otherCourse = course("OTRO", "Otro curso");
        enrol(otherCourse, teacherId, "teacher");
        assertThat(api.post(teacher, scorms(courseId) + "/sections/" + section(otherCourse), "{\"title\":\"S\"}")).hasStatus(404);
        assertThat(api.post(student, scorms(courseId) + "/sections/" + s, "{\"title\":\"S\"}")).hasStatus(403);
        assertThat(api.post(outsider, scorms(courseId) + "/sections/" + s, "{\"title\":\"S\"}")).hasStatus(403);
    }

    @Test
    void defaultsAre() {
        String id = newScorm("Inducción");
        var r = api.get(teacher, scorm(id));
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.itemId")).isEqualTo(id);
        assertThat(TenantApi.<String>json(r, "$.title")).isEqualTo("Inducción");
        assertThat(TenantApi.<Boolean>json(r, "$.available")).isTrue();
        assertThat(TenantApi.<Object>json(r, "$.settings.openAt")).isNull();
        assertThat(TenantApi.<Object>json(r, "$.settings.closeAt")).isNull();
        assertThat(TenantApi.<Integer>json(r, "$.settings.maxAttempts")).isEqualTo(1);
        assertThat(TenantApi.<String>json(r, "$.settings.scoreMethod")).isEqualTo("AVERAGE");
        assertThat(TenantApi.<String>json(r, "$.settings.attemptMethod")).isEqualTo("HIGHEST");
        assertThat(TenantApi.<Number>json(r, "$.settings.maxPoints").doubleValue()).isEqualTo(10.0);
        assertThat(TenantApi.<String>json(r, "$.settings.completion")).isEqualTo("ALL_SCOS");
        assertThat(TenantApi.<Object>json(r, "$.current")).isNull();
        assertThat(TenantApi.<Object>json(r, "$.replacement")).isNull();
        assertThat(TenantApi.<Integer>json(r, "$.attemptsCount")).isZero();
    }

    @Test
    void availabilityIsForAnyoneOfTheInstitution() {
        for (String token : List.of(admin, teacher, student, outsider)) {
            var r = api.get(token, "/api/tenant/scorm/availability");
            assertThat(r).hasStatusOk();
            assertThat(TenantApi.<Boolean>json(r, "$.available")).isTrue();
        }
    }

    /** Sin la base del contenido (ni la clave) no se puede crear: la UI lo oculta y la API lo dice. */
    @Nested
    @TestPropertySource(properties = {"app.scorm.content-base-url=", "app.scorm.signing-key="})
    class WithoutContentOrigin {

        @Test
        void createIsRefusedWhenContentIsNotConfigured() {
            var r = api.post(teacher, scorms(courseId) + "/sections/" + section(courseId), "{\"title\":\"S\"}");
            assertThat(r).hasStatus(409);
            assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("SCORM_UNAVAILABLE");
            assertThat(count("SELECT count(*) FROM course_item WHERE kind = 'SCORM'")).isZero();
            var a = api.get(student, "/api/tenant/scorm/availability");
            assertThat(a).hasStatusOk();
            assertThat(TenantApi.<Boolean>json(a, "$.available")).isFalse();
        }
    }

    // ------------------------------------------------------------------ configurar

    @Test
    void patchValidates() {
        String id = newScorm("S");
        assertInvalid(api.patch(teacher, scorm(id), "{\"maxAttempts\":0}"), "maxAttempts", "range");
        assertInvalid(api.patch(teacher, scorm(id), "{\"maxAttempts\":11}"), "maxAttempts", "range");
        assertInvalid(api.patch(teacher, scorm(id), "{\"maxAttempts\":\"dos\"}"), "maxAttempts", "invalid");
        assertInvalid(api.patch(teacher, scorm(id), "{\"maxPoints\":0}"), "maxPoints", "range");
        assertInvalid(api.patch(teacher, scorm(id), "{\"maxPoints\":1000.01}"), "maxPoints", "range");
        assertInvalid(api.patch(teacher, scorm(id), "{\"maxPoints\":1.005}"), "maxPoints", "range");
        assertInvalid(api.patch(teacher, scorm(id), "{\"maxPoints\":null}"), "maxPoints", "required");
        assertInvalid(api.patch(teacher, scorm(id), "{\"scoreMethod\":\"MEDIAN\"}"), "scoreMethod", "invalid");
        assertInvalid(api.patch(teacher, scorm(id), "{\"scoreMethod\":null}"), "scoreMethod", "required");
        assertInvalid(api.patch(teacher, scorm(id), "{\"attemptMethod\":\"BEST\"}"), "attemptMethod", "invalid");
        assertInvalid(api.patch(teacher, scorm(id), "{\"completion\":\"ANY\"}"), "completion", "invalid");
        assertInvalid(api.patch(teacher, scorm(id), "{\"openAt\":\"mañana\"}"), "openAt", "invalid");
        assertInvalid(api.patch(teacher, scorm(id), "{\"title\":\"\"}"), "title", "length");
        assertInvalid(api.patch(teacher, scorm(id), "{\"openAt\":\"2026-12-02T13:00:00Z\",\"closeAt\":\"2026-12-01T13:00:00Z\"}"),
                "closeAt", "beforeOpen");
        assertInvalid(api.patch(teacher, scorm(id), "{\"openAt\":\"2026-12-02T13:00:00Z\",\"closeAt\":\"2026-12-02T13:00:00Z\"}"),
                "closeAt", "beforeOpen");
        assertInvalid(api.patch(teacher, scorm(id), "[]"), "body", "invalid");
        // contra el valor ya guardado
        assertThat(api.patch(teacher, scorm(id), "{\"closeAt\":\"2026-12-01T13:00:00Z\"}")).hasStatusOk();
        assertInvalid(api.patch(teacher, scorm(id), "{\"openAt\":\"2026-12-03T13:00:00Z\"}"), "closeAt", "beforeOpen");
        // varios errores a la vez, sin escribir nada
        var many = api.patch(teacher, scorm(id), "{\"maxAttempts\":0,\"completion\":\"X\",\"title\":\"Nuevo\"}");
        assertInvalid(many, "maxAttempts", "range");
        assertInvalid(many, "completion", "invalid");
        var r = api.get(teacher, scorm(id));
        assertThat(TenantApi.<String>json(r, "$.title")).isEqualTo("S");
        assertThat(TenantApi.<Integer>json(r, "$.settings.maxAttempts")).isEqualTo(1);
    }

    @Test
    void absentKeepsNullClears() {
        String id = newScorm("S");
        var r = api.patch(teacher, scorm(id), """
                {"title":"Inducción 2","openAt":"2026-12-01T13:00:00Z","closeAt":"2026-12-02T13:00:00Z","maxAttempts":3,
                 "scoreMethod":"SUM","attemptMethod":"LAST","maxPoints":20.5,"completion":"FIRST_LAUNCH"}""");
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
        assertThat(TenantApi.<String>json(r, "$.title")).isEqualTo("Inducción 2");
        assertThat(TenantApi.<String>json(r, "$.settings.openAt")).isEqualTo("2026-12-01T13:00:00Z");
        assertThat(TenantApi.<String>json(r, "$.settings.closeAt")).isEqualTo("2026-12-02T13:00:00Z");
        assertThat(TenantApi.<Integer>json(r, "$.settings.maxAttempts")).isEqualTo(3);
        assertThat(TenantApi.<String>json(r, "$.settings.scoreMethod")).isEqualTo("SUM");
        assertThat(TenantApi.<String>json(r, "$.settings.attemptMethod")).isEqualTo("LAST");
        assertThat(TenantApi.<Number>json(r, "$.settings.maxPoints").doubleValue()).isEqualTo(20.5);
        assertThat(TenantApi.<String>json(r, "$.settings.completion")).isEqualTo("FIRST_LAUNCH");
        assertThat(tenantQuery(String.class, "SELECT title FROM course_item WHERE id = ?::uuid", id)).isEqualTo("Inducción 2");

        // lo que no se manda no cambia; null quita el valor (intentos ilimitados, sin cierre)
        var again = api.patch(teacher, scorm(id), "{\"maxAttempts\":null,\"closeAt\":null}");
        assertThat(again).as(TenantApi.body(again)).hasStatusOk();
        assertThat(TenantApi.<Object>json(again, "$.settings.maxAttempts")).isNull();
        assertThat(TenantApi.<Object>json(again, "$.settings.closeAt")).isNull();
        assertThat(TenantApi.<String>json(again, "$.settings.openAt")).isEqualTo("2026-12-01T13:00:00Z");
        assertThat(TenantApi.<String>json(again, "$.settings.scoreMethod")).isEqualTo("SUM");
        assertThat(TenantApi.<String>json(again, "$.settings.attemptMethod")).isEqualTo("LAST");
        assertThat(TenantApi.<Number>json(again, "$.settings.maxPoints").doubleValue()).isEqualTo(20.5);
        assertThat(TenantApi.<String>json(again, "$.settings.completion")).isEqualTo("FIRST_LAUNCH");
        assertThat(TenantApi.<String>json(again, "$.title")).isEqualTo("Inducción 2");
        assertThat(api.patch(teacher, scorm(id), "{}")).hasStatusOk();
    }

    // ------------------------------------------------------------------ subir

    @Test
    void uploadOnlyAcceptsZip() {
        String id = newScorm("S");
        var pdf = requestUpload(teacher, id, "guia.pdf", "application/pdf", 100);
        assertThat(pdf).hasStatus(422);
        assertThat(TenantApi.<String>json(pdf, "$.code")).isEqualTo("ASSET_INVALID");
        var disguised = requestUpload(teacher, id, "guia.pdf", "application/zip", 100);
        assertThat(disguised).hasStatus(422);
        assertThat(TenantApi.<String>json(disguised, "$.code")).isEqualTo("ASSET_INVALID");
        var noExtension = requestUpload(teacher, id, "zip", "application/zip", 100);
        assertThat(noExtension).hasStatus(422);
        assertThat(requestUpload(teacher, id, "Paquete.ZIP", "application/x-zip-compressed", 100)).hasStatus(201);
        var ok = requestUpload(teacher, id, "paquete.zip", "application/zip", 100);
        assertThat(ok).hasStatus(201);
        assertThat(TenantApi.<String>json(ok, "$.uploadUrl")).startsWith("memory://put/t/" + t.tenantId() + "/prv/");
        assertThat(tenantQuery(String.class, "SELECT purpose FROM asset WHERE id = ?::uuid", TenantApi.<String>json(ok, "$.assetId")))
                .isEqualTo("SCORM_PACKAGE");
        assertThat(tenantQuery(String.class, "SELECT visibility FROM asset WHERE id = ?::uuid", TenantApi.<String>json(ok, "$.assetId")))
                .isEqualTo("PRIVATE");
    }

    @Test
    void uploadRespectsTheInstitutionMaxPerFile() {
        String id = newScorm("S");
        var byDefault = requestUpload(teacher, id, "enorme.zip", "application/zip", 209_715_201L);
        assertThat(byDefault).hasStatus(422);
        assertThat(TenantApi.<String>json(byDefault, "$.code")).isEqualTo("UPLOAD_TOO_LARGE");
        maxFileBytes(1_000);
        var r = requestUpload(teacher, id, "paquete.zip", "application/zip", 1_001);
        assertThat(r).hasStatus(422);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("UPLOAD_TOO_LARGE");
        assertThat(TenantApi.<Integer>json(r, "$.maxBytes")).isEqualTo(1_000);
        assertThat(requestUpload(teacher, id, "paquete.zip", "application/zip", 1_000)).hasStatus(201);
    }

    @Test
    void completeCreatesAProcessingCurrentPackage() {
        String id = newScorm("S");
        String asset = stageZip(id, ScormTestZips.zip("varios-12-anidado"));
        var r = complete(teacher, id, asset);
        assertThat(r).as(TenantApi.body(r)).hasStatusOk();
        String pkg = TenantApi.json(r, "$.id");
        assertThat(TenantApi.<String>json(r, "$.status")).isEqualTo("PROCESSING");
        assertThat(TenantApi.<Object>json(r, "$.version")).isNull();
        assertThat(TenantApi.<List<?>>json(r, "$.toc")).isEmpty();
        assertThat(tenantQuery(String.class, "SELECT status FROM asset WHERE id = ?::uuid", asset)).isEqualTo("READY");
        assertThat(tenantQuery(String.class, "SELECT asset_id::text FROM scorm_package WHERE id = ?::uuid", pkg)).isEqualTo(asset);
        assertThat(currentPackage(id)).isEqualTo(pkg);

        var view = api.get(teacher, scorm(id));
        assertThat(TenantApi.<String>json(view, "$.current.id")).isEqualTo(pkg);
        assertThat(TenantApi.<String>json(view, "$.current.status")).isEqualTo("PROCESSING");
        assertThat(TenantApi.<Object>json(view, "$.replacement")).isNull();

        // completar dos veces el mismo .zip no crea otro paquete
        var twice = complete(teacher, id, asset);
        assertThat(twice).hasStatusOk();
        assertThat(TenantApi.<String>json(twice, "$.id")).isEqualTo(pkg);
        assertThat(count("SELECT count(*) FROM scorm_package WHERE item_id = ?::uuid", id)).isEqualTo(1);

        process(pkg);
        view = api.get(teacher, scorm(id));
        assertThat(TenantApi.<String>json(view, "$.current.status")).isEqualTo("READY");
        assertThat(TenantApi.<String>json(view, "$.current.version")).isEqualTo("1.2");
        assertThat(TenantApi.<Integer>json(view, "$.current.fileCount")).isPositive();
        assertThat(TenantApi.<Number>json(view, "$.current.unzippedBytes").longValue()).isPositive();
        assertThat(TenantApi.<String>json(view, "$.current.readyAt")).isNotNull();
        assertThat(TenantApi.<String>json(view, "$.current.createdAt")).isNotNull();
        assertThat(TenantApi.<Object>json(view, "$.current.failureReason")).isNull();
        List<Map<String, Object>> toc = TenantApi.json(view, "$.current.toc");
        assertThat(toc).isNotEmpty();
        assertThat(toc).allSatisfy(n -> assertThat(n).containsKeys("id", "parentId", "title", "kind", "position"));
        assertThat(toc.getFirst().get("parentId")).isNull();
        assertThat(toc.stream().map(n -> n.get("kind")).toList()).contains("SCO");
        // el primer nodo es raíz y cada hijo viene después de su padre
        List<Object> seen = new java.util.ArrayList<>();
        for (Map<String, Object> n : toc) {
            if (n.get("parentId") != null) assertThat(seen).contains(n.get("parentId"));
            seen.add(n.get("id"));
        }
    }

    @Test
    void secondUploadIsAReplacementUntilReady() {
        String id = readyActivity("S", "una-12");
        String first = currentPackage(id);
        String second = upload(id, ScormTestZips.zip("dos-2004-3a"));
        var view = api.get(teacher, scorm(id));
        assertThat(TenantApi.<String>json(view, "$.current.id")).isEqualTo(first);
        assertThat(TenantApi.<String>json(view, "$.current.status")).isEqualTo("READY");
        assertThat(TenantApi.<String>json(view, "$.replacement.id")).isEqualTo(second);
        assertThat(TenantApi.<String>json(view, "$.replacement.status")).isEqualTo("PROCESSING");

        process(second);
        view = api.get(teacher, scorm(id));
        assertThat(TenantApi.<String>json(view, "$.current.id")).isEqualTo(second);
        assertThat(TenantApi.<String>json(view, "$.current.version")).isEqualTo("2004");
        assertThat(TenantApi.<Object>json(view, "$.replacement")).isNull();
        assertThat(tenantQuery(Boolean.class, "SELECT superseded_at IS NOT NULL FROM scorm_package WHERE id = ?::uuid", first)).isTrue();
    }

    /** La cuota se vuelve a comprobar al completar, con el .zip ya READY y bajo el bloqueo de la institución: si no cabe, se borra. */
    @Test
    void completeRechecksTheQuotaAndDeletesTheZipThatDoesNotFit() {
        String id = newScorm("S");
        String asset = stageZip(id, ScormTestZips.zip("una-12"));
        fileBytesLimit(1);   // se bajó la cuota mientras subía

        var r = complete(teacher, id, asset);
        assertThat(r).hasStatus(409);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("QUOTA_EXCEEDED");
        assertThat(count("SELECT count(*) FROM asset WHERE id = ?::uuid", asset)).isZero();
        assertThat(count("SELECT count(*) FROM scorm_package WHERE item_id = ?::uuid", id)).isZero();
    }

    /** El ítem se borra mientras se completa la subida: el .zip ya READY no queda huérfano contando en la cuota. */
    @Test
    void completeDeletesTheZipWhenTheItemIsDeletedMeanwhile() {
        String id = newScorm("S");
        String asset = stageZip(id, ScormTestZips.zip("una-12"));
        storage.onNextHead(() -> tenantSql(j -> j.update("DELETE FROM course_item WHERE id = ?::uuid", id)));

        assertThat(complete(teacher, id, asset)).hasStatus(404);
        assertThat(count("SELECT count(*) FROM asset WHERE id = ?::uuid", asset)).isZero();
    }

    @Test
    void uploadWhileAReplacementIsProcessingIs409() {
        String id = readyActivity("S", "una-12");
        String b = stageZip(id, ScormTestZips.zip("dos-2004-3a"));
        String c = stageZip(id, ScormTestZips.zip("dos-2004-4a"));
        assertThat(complete(teacher, id, b)).hasStatusOk();

        var r = complete(teacher, id, c);
        assertThat(r).hasStatus(409);
        assertThat(TenantApi.<String>json(r, "$.code")).isEqualTo("CONFLICT");
        assertThat(TenantApi.<String>json(r, "$.reason")).isEqualTo("processing");
        var ticket = requestUpload(teacher, id, "paquete.zip", "application/zip", 100);
        assertThat(ticket).hasStatus(409);
        assertThat(TenantApi.<String>json(ticket, "$.reason")).isEqualTo("processing");
        assertThat(count("SELECT count(*) FROM scorm_package WHERE item_id = ?::uuid", id)).isEqualTo(2);
    }

    @Test
    void failedReplacementIsDiscardedByTheNextUpload() {
        String id = readyActivity("S", "una-12");
        String current = currentPackage(id);
        String failed = upload(id, ScormTestZips.notAZip());
        process(failed);
        var view = api.get(teacher, scorm(id));
        assertThat(TenantApi.<String>json(view, "$.replacement.id")).isEqualTo(failed);
        assertThat(TenantApi.<String>json(view, "$.replacement.status")).isEqualTo("FAILED");
        assertThat(TenantApi.<String>json(view, "$.replacement.failureReason")).isEqualTo("not-zip");
        String failedAsset = tenantQuery(String.class, "SELECT asset_id::text FROM scorm_package WHERE id = ?::uuid", failed);

        String next = upload(id, ScormTestZips.zip("dos-2004-3a"));
        assertThat(count("SELECT count(*) FROM scorm_package WHERE id = ?::uuid", failed)).isZero();
        assertThat(count("SELECT count(*) FROM asset WHERE id = ?::uuid", failedAsset)).isZero();
        view = api.get(teacher, scorm(id));
        assertThat(TenantApi.<String>json(view, "$.current.id")).isEqualTo(current);
        assertThat(TenantApi.<String>json(view, "$.replacement.id")).isEqualTo(next);
        assertThat(TenantApi.<String>json(view, "$.replacement.status")).isEqualTo("PROCESSING");
    }

    @Test
    void aFailedCurrentPackageWithoutAttemptsIsDeletedByTheNextUpload() {
        String id = newScorm("S");
        String failed = upload(id, ScormTestZips.notAZip());
        process(failed);
        assertThat(TenantApi.<String>json(api.get(teacher, scorm(id)), "$.current.status")).isEqualTo("FAILED");
        String failedAsset = tenantQuery(String.class, "SELECT asset_id::text FROM scorm_package WHERE id = ?::uuid", failed);

        String next = upload(id, ScormTestZips.zip("una-12"));
        assertThat(count("SELECT count(*) FROM scorm_package WHERE id = ?::uuid", failed)).isZero();
        assertThat(count("SELECT count(*) FROM asset WHERE id = ?::uuid", failedAsset)).isZero();
        var view = api.get(teacher, scorm(id));
        assertThat(TenantApi.<String>json(view, "$.current.id")).isEqualTo(next);
        assertThat(TenantApi.<Object>json(view, "$.replacement")).isNull();
    }

    @Test
    void attemptsAreCounted() {
        String id = readyActivity("S", "una-12");
        String pkg = currentPackage(id);
        tenantSql(j -> j.update("INSERT INTO scorm_attempt(id, tenant_id, item_id, user_id, number, package_id) VALUES (?, ?, ?::uuid, ?, 1, ?::uuid)",
                UUID.randomUUID(), t.tenantId(), id, studentId, pkg));
        assertThat(TenantApi.<Integer>json(api.get(teacher, scorm(id)), "$.attemptsCount")).isEqualTo(1);
    }

    // ------------------------------------------------------------------ permisos

    @Test
    void otherPersonsAssetIs404() {
        String id = newScorm("S");
        byte[] zip = bytes(ScormTestZips.zip("una-12"));
        var adminTicket = requestUpload(admin, id, "paquete.zip", "application/zip", zip.length);
        assertThat(adminTicket).hasStatus(201);
        String adminAsset = TenantApi.json(adminTicket, "$.assetId");
        storage.put(TenantApi.<String>json(adminTicket, "$.uploadUrl").substring("memory://put/".length()), "application/zip", zip);
        assertThat(complete(teacher, id, adminAsset)).hasStatus(404);
        assertThat(complete(teacher, id, UUID.randomUUID().toString())).hasStatus(404);

        // un archivo de otro propósito (material del curso) tampoco
        var material = api.post(teacher, "/api/tenant/courses/" + courseId + "/material/uploads",
                "{\"filename\":\"guia.pdf\",\"contentType\":\"application/pdf\",\"sizeBytes\":4}");
        assertThat(material).hasStatus(201);
        assertThat(complete(teacher, id, TenantApi.json(material, "$.assetId"))).hasStatus(404);
        assertThat(count("SELECT count(*) FROM scorm_package WHERE item_id = ?::uuid", id)).isZero();
        // la dueña sí puede
        assertThat(complete(admin, id, adminAsset)).hasStatusOk();
    }

    @Test
    void studentGets404OnStaffView() {
        String id = newScorm("S");
        assertThat(api.get(student, scorm(id))).hasStatus(404);
        assertThat(api.get(outsider, scorm(id))).hasStatus(404);
        assertThat(api.get(admin, scorm(id))).hasStatusOk();
        assertThat(api.get(teacher, scorm(UUID.randomUUID().toString()))).hasStatus(404);
        String other = course("OTRO", "Otro curso");
        assertThat(api.get(admin, scorms(other) + "/" + id)).hasStatus(404);        // el ítem es de otro curso
        assertThat(api.patch(student, scorm(id), "{\"maxAttempts\":2}")).hasStatus(403);
        assertThat(requestUpload(student, id, "paquete.zip", "application/zip", 100)).hasStatus(403);
        assertThat(api.patch(admin, scorms(other) + "/" + id, "{\"maxAttempts\":2}")).hasStatus(404);
    }

    @Test
    void aGraderWithoutCourseUpdateReadsButCannotEdit() {
        UUID assistantId = UUID.fromString(api.createUser(admin, "ayudante"));
        enrol(courseId, assistantId, "assistant");
        String assistant = api.login("ayudante", "ClaveUser123");
        String id = newScorm("S");
        assertThat(api.get(assistant, scorm(id))).hasStatusOk();
        assertThat(api.patch(assistant, scorm(id), "{\"maxAttempts\":2}")).hasStatus(403);
        assertThat(requestUpload(assistant, id, "paquete.zip", "application/zip", 100)).hasStatus(403);
    }

    @Test
    void readOnlyCourseIs409() {
        String id = newScorm("S");
        String asset = stageZip(id, ScormTestZips.zip("una-12"));
        String s = section(courseId);
        closeCoursePeriod();
        var patch = api.patch(teacher, scorm(id), "{\"maxAttempts\":2}");
        assertThat(patch).hasStatus(409);
        assertThat(TenantApi.<String>json(patch, "$.code")).isEqualTo("COURSE_READ_ONLY");
        assertThat(api.post(teacher, scorms(courseId) + "/sections/" + s, "{\"title\":\"S\"}")).hasStatus(409);
        assertThat(requestUpload(teacher, id, "paquete.zip", "application/zip", 100)).hasStatus(409);
        assertThat(complete(teacher, id, asset)).hasStatus(409);
        assertThat(api.get(teacher, scorm(id))).hasStatusOk();
    }
}
