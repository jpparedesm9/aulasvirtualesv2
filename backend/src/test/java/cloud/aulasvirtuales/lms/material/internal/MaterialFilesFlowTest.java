package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

@Import(MaterialFlowSupport.MemoryStorage.class)
class MaterialFilesFlowTest extends MaterialFlowSupport {

    static final String PDF = "application/pdf";
    static final byte[] FOUR = {1, 2, 3, 4};

    String file(String itemId, String disposition) { return "/api/tenant/items/" + itemId + "/file?disposition=" + disposition; }

    @SuppressWarnings("unchecked")
    String assetOf(String itemId) {
        return ((List<Object>) TenantApi.json(getMaterial(teacher, false), "$.sections[*].items[?(@.id=='" + itemId + "')].file.assetId"))
                .get(0).toString();
    }

    @Test
    void teacherUploadsAFileAndStudentsDownloadItOncePublished() {
        String s = section("Lecturas");
        String item = uploadFile(s, "guia.pdf", PDF, FOUR);
        var view = getMaterial(teacher, false);
        assertThat(view).bodyJson().extractingPath("$.sections[0].items[0].kind").isEqualTo("FILE");
        assertThat(view).bodyJson().extractingPath("$.sections[0].items[0].title").isEqualTo("guia");
        assertThat(view).bodyJson().extractingPath("$.sections[0].items[0].file.sizeBytes").isEqualTo(4);
        assertThat(view).bodyJson().extractingPath("$.sections[0].items[0].file.contentType").isEqualTo(PDF);
        assertThat(api.get(teacher, "/api/tenant/courses/" + courseId + "/material/quota")).bodyJson().extractingPath("$.fileBytesUsed").isEqualTo(4);

        assertThat(api.get(student, file(item, "inline"))).hasStatus(404);
        publishSection(s);
        publishItem(item);
        String assetId = assetOf(item);
        var r = api.get(student, file(item, "inline"));
        assertThat(r).hasStatusOk();
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(r).bodyJson().extractingPath("$.url")
                .isEqualTo("memory://get/" + key(assetId) + "?disposition=" + URLEncoder.encode("inline; filename=\"guia.pdf\"", StandardCharsets.UTF_8));
        assertThat(api.get(student, file(item, "attachment"))).bodyJson().extractingPath("$.url").asString().contains("attachment");
        assertThat(api.get(outsider, file(item, "inline"))).hasStatus(403);
    }

    @Test
    void svgIsAlwaysDownloadedAsAttachment() {
        String s = section("Imágenes");
        String item = uploadFile(s, "dibujo.svg", "image/svg+xml", FOUR);
        assertThat(api.get(teacher, file(item, "inline"))).hasStatusOk().bodyJson().extractingPath("$.url").asString()
                .contains("attachment").doesNotContain("inline");
    }

    @Test
    void studentCannotDownloadHiddenFiles() {
        String s = section("Borrador");
        String item = uploadFile(s, "guia.pdf", PDF, FOUR);
        publishItem(item);                                   // ítem publicado, sección en borrador
        assertThat(api.get(student, file(item, "attachment"))).hasStatus(404);
        String linkItem = link(s, "Enlace", "https://example.org");
        assertThat(api.get(teacher, file(linkItem, "attachment"))).hasStatus(404);
    }

    @Test
    void aFilenameThatIsOnlyAnExtensionKeepsTheOriginalNameAsTitle() {
        String s = section("Ocultos");
        String asset = ticket(teacher, ".pdf", PDF, 4);
        storage.put(key(asset), PDF, FOUR);
        var r = createFile(teacher, s, asset, "");
        assertThat(r).hasStatus(201).bodyJson().extractingPath("$.title").isEqualTo(".pdf");
    }

    @Test
    void quotaIsRecheckedWhenTheUploadCompletes() {
        setQuota(20L, null);
        String s = section("Cuota");
        String a = ticket(teacher, "a.pdf", PDF, 6);         // los dos tickets caben mientras la cuota era 20
        String b = ticket(teacher, "b.pdf", PDF, 6);
        setQuota(10L, null);                                 // la cuota baja antes de completar: al completar solo cabe uno
        storage.put(key(a), PDF, new byte[6]);
        storage.put(key(b), PDF, new byte[6]);
        assertThat(createFile(teacher, s, a, "A")).hasStatus(201);
        var r = createFile(teacher, s, b, "B");
        assertThat(r).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("QUOTA_EXCEEDED");
        assertThat(r).bodyJson().extractingPath("$.availableBytes").isEqualTo(4);
        assertThat(storage.exists(key(b))).isFalse();
        assertThat(api.get(teacher, "/api/tenant/courses/" + courseId + "/material/quota")).bodyJson().extractingPath("$.fileBytesUsed").isEqualTo(6);
    }

    /**
     * Dos subidas aceptadas en el ticket que acaban a la vez: la cuota solo admite una. Van a cursos DISTINTOS a propósito: el
     * bloqueo del curso no las serializa, solo el de la institución (el mismo flujo de producción, sin SQL directo).
     */
    @Test
    void concurrentCompletionsInDifferentCoursesNeverExceedTheQuotaAndExactlyOneWins() throws Exception {
        String course2 = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"MAT2\",\"fullName\":\"Material 2\"}"), "$.id");
        enrolIn(course2, teacherId, "teacher");
        String s1 = section("Carrera 1");
        String s2 = TenantApi.json(api.post(teacher, "/api/tenant/courses/" + course2 + "/sections", "{\"title\":\"Carrera 2\"}"), "$.id");
        for (int round = 0; round < 6; round++) {
            setQuota(20L, null);                             // los dos tickets caben; luego la cuota baja y solo cabe una subida
            String a = ticket(teacher, "a" + round + ".pdf", PDF, 6);
            String b = ticket(teacher, "b" + round + ".pdf", PDF, 6);
            setQuota(10L, null);
            storage.put(key(a), PDF, new byte[6]);
            storage.put(key(b), PDF, new byte[6]);
            CountDownLatch start = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            List<Integer> statuses = new ArrayList<>();
            try {
                List<Future<Integer>> futures = new ArrayList<>();
                futures.add(pool.submit(() -> { start.await(); return createFile(teacher, s1, a, "A").getResponse().getStatus(); }));
                futures.add(pool.submit(() -> { start.await(); return createFile(teacher, s2, b, "B").getResponse().getStatus(); }));
                start.countDown();
                for (Future<Integer> f : futures) statuses.add(f.get(60, TimeUnit.SECONDS));
            } finally {
                pool.shutdownNow();
            }
            assertThat(statuses).as("ronda %d", round).containsExactlyInAnyOrder(201, 409);
            assertThat(api.get(teacher, "/api/tenant/courses/" + courseId + "/material/quota"))
                    .bodyJson().extractingPath("$.fileBytesUsed").isEqualTo(6);
            assertThat(storage.exists(key(a)) ^ storage.exists(key(b))).as("solo sobrevive el objeto del ganador").isTrue();
            // libera la cuota para la ronda siguiente
            String winnerCourse = storage.exists(key(a)) ? courseId : course2;
            List<Object> ids = TenantApi.json(api.get(teacher, "/api/tenant/courses/" + winnerCourse + "/material"), "$.sections[*].items[*].id");
            for (Object id : ids) assertThat(api.delete(teacher, "/api/tenant/items/" + id)).hasStatus(204);
        }
    }

    private void enrolIn(String course, String userId, String role) {
        assertThat(api.post(admin, "/api/tenant/courses/" + course + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"%s\"}".formatted(userId, role))).hasStatus(201);
    }

    @Test
    void sizeMismatchesAndForeignAssetsAreRejected() {
        String s = section("Archivos");
        String declared4 = ticket(teacher, "a.pdf", PDF, 4);
        storage.put(key(declared4), PDF, new byte[3]);
        assertThat(createFile(teacher, s, declared4, "A")).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("ASSET_INVALID");
        assertThat(storage.exists(key(declared4))).isFalse();

        String adminAsset = ticket(admin, "b.pdf", PDF, 4);
        storage.put(key(adminAsset), PDF, FOUR);
        assertThat(createFile(teacher, s, adminAsset, "B")).hasStatus(403);
        assertThat(createFile(admin, s, adminAsset, "B")).hasStatus(201);
        assertThat(createFile(admin, s, adminAsset, "Otra vez")).hasStatus(409);
    }

    @Test
    void deletingTheItemOrTheCourseRemovesTheObjects() {
        String s = section("Borrar");
        String one = uploadFile(s, "uno.pdf", PDF, FOUR);
        String two = uploadFile(s, "dos.pdf", PDF, FOUR);
        link(s, "Enlace", "https://example.org");
        String keyOne = key(assetOf(one));
        String keyTwo = key(assetOf(two));
        assertThat(api.delete(teacher, "/api/tenant/items/" + one)).hasStatus(204);
        assertThat(storage.exists(keyOne)).isFalse();
        assertThat(storage.exists(keyTwo)).isTrue();
        assertThat(api.delete(admin, "/api/tenant/courses/" + courseId)).hasStatus(204);
        assertThat(storage.exists(keyTwo)).isFalse();
    }

    @Test
    void deletingASectionRemovesItsFilesAndFreesTheQuota() {
        String s = section("Sección con archivos");
        String item = uploadFile(s, "uno.pdf", PDF, FOUR);
        String objectKey = key(assetOf(item));
        assertThat(api.delete(teacher, "/api/tenant/sections/" + s)).hasStatus(204);
        assertThat(storage.exists(objectKey)).isFalse();
        assertThat(api.get(teacher, "/api/tenant/courses/" + courseId + "/material/quota")).bodyJson().extractingPath("$.fileBytesUsed").isEqualTo(0);
    }

    @Test
    void anAssetUploadedForAnotherInstitutionOrWithoutAnObjectCannotBeAttached() {
        String s = section("Ajenos");
        TestFixtures.ProvisionedTenant other = fixtures.provision("matf2");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        String otherCourse = TenantApi.json(otherApi.post(otherAdmin, "/api/tenant/courses", "{\"shortName\":\"X\",\"fullName\":\"X\"}"), "$.id");
        var t2 = otherApi.post(otherAdmin, "/api/tenant/courses/" + otherCourse + "/material/uploads",
                "{\"filename\":\"x.pdf\",\"contentType\":\"application/pdf\",\"sizeBytes\":4}");
        assertThat(t2).hasStatus(201);
        String foreignAsset = TenantApi.json(t2, "$.assetId");
        assertThat(createFile(admin, s, foreignAsset, "Robado")).hasStatus(404);
        String noObject = ticket(teacher, "vacio.pdf", PDF, 4);                 // ticket sin PUT
        assertThat(createFile(teacher, s, noObject, "Vacío")).hasStatus(422);
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].items.length()").isEqualTo(0);
    }

    @Test
    void otherInstitutionsAndTeachersOfOtherCoursesCannotCompleteDownloadOrDeleteFiles() {
        String s = section("Privada");
        String item = uploadFile(s, "guia.pdf", PDF, FOUR);
        publishSection(s);
        publishItem(item);
        String pending = ticket(teacher, "pendiente.pdf", PDF, 4);
        storage.put(key(pending), PDF, FOUR);
        String objectKey = key(assetOf(item));

        TestFixtures.ProvisionedTenant other = fixtures.provision("matf3");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.get(otherAdmin, file(item, "inline"))).hasStatus(404);
        assertThat(otherApi.delete(otherAdmin, "/api/tenant/items/" + item)).hasStatus(404);
        assertThat(otherApi.post(otherAdmin, "/api/tenant/sections/" + s + "/items",
                "{\"kind\":\"FILE\",\"assetId\":\"%s\"}".formatted(pending))).hasStatus(404);

        String course2 = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"MAT2\",\"fullName\":\"Material 2\"}"), "$.id");
        String teacher2Id = api.createUser(admin, "profe2");
        assertThat(api.post(admin, "/api/tenant/courses/" + course2 + "/enrollments",
                "{\"userIds\":[\"%s\"],\"roleCode\":\"teacher\"}".formatted(teacher2Id))).hasStatus(201);
        String teacher2 = api.login("profe2", "ClaveUser123");
        assertThat(api.get(teacher2, file(item, "inline"))).hasStatus(403);
        assertThat(api.delete(teacher2, "/api/tenant/items/" + item)).hasStatus(403);
        assertThat(createFile(teacher2, s, pending, "Intruso")).hasStatus(403);

        assertThat(storage.exists(objectKey)).isTrue();
        assertThat(api.get(student, file(item, "inline"))).hasStatusOk();
        assertThat(getMaterial(teacher, false)).bodyJson().extractingPath("$.sections[0].items.length()").isEqualTo(1);
    }

    @Test
    void studentsCannotCompleteOrDeleteFiles() {
        String s = section("Solo docentes");
        String item = uploadFile(s, "guia.pdf", PDF, FOUR);
        publishSection(s);
        publishItem(item);
        String pending = ticket(teacher, "pendiente.pdf", PDF, 4);
        storage.put(key(pending), PDF, FOUR);
        assertThat(createFile(student, s, pending, "Alumna")).hasStatus(403);
        assertThat(api.delete(student, "/api/tenant/items/" + item)).hasStatus(403);
        assertThat(api.delete(outsider, "/api/tenant/items/" + item)).hasStatus(403);
    }
}
