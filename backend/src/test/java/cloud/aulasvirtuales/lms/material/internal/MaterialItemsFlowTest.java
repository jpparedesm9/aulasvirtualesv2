package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.material.ItemDeleted;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

@Import(MaterialFlowSupport.MemoryStorage.class)
@RecordApplicationEvents
class MaterialItemsFlowTest extends MaterialFlowSupport {

    @Autowired Videos videos;
    @Autowired ApplicationEvents events;

    String items(String sectionId) { return "/api/tenant/sections/" + sectionId + "/items"; }

    @Test
    void linksDefaultToTheirHostAndRejectDangerousSchemes() {
        String s = section("Unidad 1");
        var r = api.post(teacher, items(s), "{\"kind\":\"LINK\",\"url\":\"https://example.org/libro?x=1\"}");
        assertThat(r).hasStatus(201).bodyJson().extractingPath("$.title").isEqualTo("example.org");
        assertThat(r).bodyJson().extractingPath("$.link.url").isEqualTo("https://example.org/libro?x=1");
        assertThat(r).bodyJson().extractingPath("$.status").isEqualTo("DRAFT");
        assertThat(r).bodyJson().extractingPath("$.visibleToStudents").isEqualTo(false);
        for (String bad : List.of("javascript:alert(1)", "JAVASCRIPT:alert(1)", "data:text/html,hola", "ftp://example.org",
                "https://user:pw@example.org", "//example.org", "https://")) {
            assertThat(api.post(teacher, items(s), "{\"kind\":\"LINK\",\"url\":\"%s\"}".formatted(bad)))
                    .as(bad).hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("LINK_INVALID");
        }
        assertThat(api.post(teacher, items(s), "{\"kind\":\"LINK\"}")).hasStatus(422);
        assertThat(itemTitles(teacher, s)).containsExactly("example.org");
    }

    @Test
    void youTubeLinksBecomeNoCookieVideos() {
        String s = section("Vídeos");
        var r = api.post(teacher, items(s), "{\"kind\":\"VIDEO\",\"url\":\"https://youtu.be/dQw4w9WgXcQ\"}");
        assertThat(r).hasStatus(201).bodyJson().extractingPath("$.kind").isEqualTo("VIDEO");
        assertThat(r).bodyJson().extractingPath("$.title").isEqualTo("Vídeo de YouTube");
        assertThat(r).bodyJson().extractingPath("$.video.provider").isEqualTo("YOUTUBE");
        assertThat(r).bodyJson().extractingPath("$.video.embedUrl").isEqualTo("https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ");
        assertThat(r).bodyJson().extractingPath("$.video.thumbnailUrl").isEqualTo("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg");
        assertThat(api.post(teacher, items(s), "{\"kind\":\"VIDEO\",\"title\":\"Clase grabada\",\"url\":\"https://www.youtube.com/watch?v=dQw4w9WgXcQ\"}"))
                .hasStatus(201).bodyJson().extractingPath("$.title").isEqualTo("Clase grabada");
        assertThat(api.post(teacher, items(s), "{\"kind\":\"VIDEO\",\"url\":\"https://vimeo.com/1\"}"))
                .hasStatus(422).bodyJson().extractingPath("$.code").isEqualTo("LINK_INVALID");
        assertThat(api.post(teacher, items(s), "{\"kind\":\"PAGE\",\"title\":\"Página\"}")).hasStatus(422);
        // las actividades se crean desde su módulo, no por la ruta genérica
        assertThat(api.post(teacher, items(s), "{\"kind\":\"QUIZ\",\"title\":\"Parcial\"}")).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(api.post(teacher, items(s), "{\"kind\":\"SCORM\",\"title\":\"Paquete\"}")).hasStatus(422)
                .bodyJson().extractingPath("$.code").isEqualTo("VALIDATION");
        assertThat(itemTitles(teacher, s)).containsExactly("Vídeo de YouTube", "Clase grabada");
    }

    @Test
    void itemsCanBeRenamedMovedAcrossSectionsAndDeleted() {
        String a = section("A");
        String b = section("B");
        String l1 = link(a, "Uno", "https://example.org/1");
        String l2 = link(a, "Dos", "https://example.org/2");
        link(b, "Tres", "https://example.org/3");
        String v = youtube(b, "https://youtu.be/dQw4w9WgXcQ");

        assertThat(api.patch(teacher, "/api/tenant/items/" + l1, "{\"title\":\"Primero\"}"))
                .hasStatusOk().bodyJson().extractingPath("$.title").isEqualTo("Primero");
        assertThat(api.patch(teacher, "/api/tenant/items/" + l1, "{\"url\":\"https://example.org/nuevo\"}"))
                .hasStatusOk().bodyJson().extractingPath("$.link.url").isEqualTo("https://example.org/nuevo");
        assertThat(api.patch(teacher, "/api/tenant/items/" + l1, "{\"url\":\"javascript:alert(1)\"}")).hasStatus(422);
        assertThat(api.patch(teacher, "/api/tenant/items/" + l1, "{\"url\":\"data:text/html,x\"}")).hasStatus(422);
        assertThat(api.patch(teacher, "/api/tenant/items/" + l1, "{\"title\":\"   \"}")).hasStatus(422);
        assertThat(api.patch(teacher, "/api/tenant/items/" + v, "{\"url\":\"https://example.org\"}")).hasStatus(422);

        assertThat(api.post(teacher, "/api/tenant/items/" + l2 + "/move", "{\"sectionId\":\"%s\",\"position\":0}".formatted(b)))
                .hasStatusOk().bodyJson().extractingPath("$.sectionId").isEqualTo(b);
        assertThat(itemTitles(teacher, a)).containsExactly("Primero");
        assertThat(itemTitles(teacher, b)).containsExactly("Dos", "Tres", "Vídeo de YouTube");
        assertThat((List<Object>) TenantApi.json(getMaterial(teacher, false), "$.sections[?(@.id=='" + b + "')].items[*].position"))
                .containsExactly(0, 1, 2);

        List<Object> videoIds = TenantApi.json(getMaterial(teacher, false), "$.sections[*].items[?(@.id=='" + v + "')].video.videoId");
        UUID videoId = UUID.fromString((String) videoIds.get(0));
        assertThat(api.delete(teacher, "/api/tenant/items/" + v)).hasStatus(204);
        assertThat(TenantContext.runAs(t.tenantId(), () -> videos.find(videoId))).isEmpty();
        assertThat(itemTitles(teacher, b)).containsExactly("Dos", "Tres");
        assertThat(events.stream(ItemDeleted.class).map(ItemDeleted::itemId))
                .containsExactly(UUID.fromString(v));
    }

    @Test
    void movingWithinTheSameSectionReordersAndClampsThePosition() {
        String s = section("A");
        String x = link(s, "X", "https://example.org/x");
        link(s, "Y", "https://example.org/y");
        link(s, "Z", "https://example.org/z");
        assertThat(api.post(teacher, "/api/tenant/items/" + x + "/move", "{\"sectionId\":\"%s\",\"position\":2}".formatted(s))).hasStatusOk();
        assertThat(itemTitles(teacher, s)).containsExactly("Y", "Z", "X");
        assertThat(api.post(teacher, "/api/tenant/items/" + x + "/move", "{\"sectionId\":\"%s\",\"position\":99}".formatted(s))).hasStatusOk();
        assertThat(itemTitles(teacher, s)).containsExactly("Y", "Z", "X");
        assertThat(api.post(teacher, "/api/tenant/items/" + x + "/move", "{\"sectionId\":\"%s\",\"position\":0}".formatted(s))).hasStatusOk();
        assertThat(itemTitles(teacher, s)).containsExactly("X", "Y", "Z");
        assertThat((List<Object>) TenantApi.json(getMaterial(teacher, false), "$.sections[0].items[*].position")).containsExactly(0, 1, 2);
    }

    @Test
    void deletingASectionDeletesItsItemsAndCleansUpTheirYouTubeVideos() {
        String a = section("A");
        String keep = section("B");
        String l = link(a, "Enlace", "https://example.org/1");
        String v = youtube(a, "https://youtu.be/dQw4w9WgXcQ");
        String other = youtube(keep, "https://youtu.be/9bZkp7q19f0");
        List<Object> ids = TenantApi.json(getMaterial(teacher, false), "$.sections[?(@.id=='" + a + "')].items[?(@.kind=='VIDEO')].video.videoId");
        UUID videoId = UUID.fromString((String) ids.get(0));
        List<Object> keptIds = TenantApi.json(getMaterial(teacher, false), "$.sections[?(@.id=='" + keep + "')].items[*].video.videoId");
        UUID keptVideo = UUID.fromString((String) keptIds.get(0));

        assertThat(api.delete(teacher, "/api/tenant/sections/" + a)).hasStatus(204);

        assertThat(TenantContext.runAs(t.tenantId(), () -> videos.find(videoId))).isEmpty();
        assertThat(TenantContext.runAs(t.tenantId(), () -> videos.find(keptVideo))).isPresent();
        assertThat(sectionTitles(teacher)).containsExactly("B");
        assertThat(itemTitles(teacher, keep)).hasSize(1);
        assertThat(events.stream(ItemDeleted.class).toList()).extracting(ItemDeleted::itemId)
                .containsExactlyInAnyOrder(UUID.fromString(l), UUID.fromString(v));
        assertThat(events.stream(ItemDeleted.class).toList()).extracting(ItemDeleted::kind)
                .containsExactlyInAnyOrder(ItemKind.LINK, ItemKind.VIDEO);
        assertThat(api.delete(teacher, "/api/tenant/items/" + other)).hasStatus(204);
    }

    @Test
    void concurrentItemMovesAndRenamesKeepPositionsDenseAndTitlesIntact() throws Exception {
        String a = section("A");
        String b = section("B");
        List<String> sectionIds = List.of(a, b);
        List<String> itemIds = new ArrayList<>();
        List<String> base = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            base.add("T" + i);
            itemIds.add(link(sectionIds.get(i % 2), "T" + i, "https://example.org/" + i));
        }
        int ops = 120;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(12);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < ops; i++) {
                String id = itemIds.get(i % itemIds.size());
                int n = i;
                results.add(pool.submit(() -> {
                    start.await();
                    return n % 3 == 0
                            ? api.post(teacher, "/api/tenant/items/" + id + "/move",
                                    "{\"sectionId\":\"%s\",\"position\":%d}".formatted(sectionIds.get((n / 3) % 2), n % 4)).getResponse().getStatus()
                            : api.patch(teacher, "/api/tenant/items/" + id, "{\"title\":\"T%d-r%d\"}".formatted(itemIds.indexOf(id), n))
                                    .getResponse().getStatus();
                }));
            }
            start.countDown();
            for (Future<Integer> f : results) assertThat(f.get(60, TimeUnit.SECONDS)).isEqualTo(200);
        } finally {
            pool.shutdownNow();
        }
        List<Object> all = TenantApi.json(getMaterial(teacher, false), "$.sections[*].items[*].title");
        assertThat(all.stream().map(o -> ((String) o).replaceAll("-r\\d+$", "")).toList()).containsExactlyInAnyOrderElementsOf(base);
        for (String s : sectionIds) {
            List<Object> pos = TenantApi.json(getMaterial(teacher, false), "$.sections[?(@.id=='" + s + "')].items[*].position");
            assertThat(pos).isEqualTo(java.util.stream.IntStream.range(0, pos.size()).boxed().map(x -> (Object) x).toList());
        }
        assertThat(all).hasSize(6);
    }

    @Test
    void onlyEditorsManageItemsAndSectionsOfOtherCoursesAreOffLimits() {
        String s = section("A");
        String l = link(s, "Uno", "https://example.org/1");
        for (String who : List.of(student, outsider)) {
            assertThat(api.post(who, items(s), "{\"kind\":\"LINK\",\"url\":\"https://example.org\"}")).hasStatus(403);
            assertThat(api.patch(who, "/api/tenant/items/" + l, "{\"title\":\"X\"}")).hasStatus(403);
            assertThat(api.post(who, "/api/tenant/items/" + l + "/move", "{\"sectionId\":\"%s\",\"position\":0}".formatted(s))).hasStatus(403);
            assertThat(api.delete(who, "/api/tenant/items/" + l)).hasStatus(403);
        }
        assertThat(itemTitles(teacher, s)).containsExactly("Uno");
        String otherCourse = TenantApi.json(api.post(admin, "/api/tenant/courses", "{\"shortName\":\"OTRO\",\"fullName\":\"Otro\"}"), "$.id");
        String foreignSection = TenantApi.json(api.post(admin, "/api/tenant/courses/" + otherCourse + "/sections", "{\"title\":\"Ajena\"}"), "$.id");
        assertThat(api.post(admin, "/api/tenant/items/" + l + "/move", "{\"sectionId\":\"%s\",\"position\":0}".formatted(foreignSection)))
                .hasStatus(404);
        assertThat(api.post(admin, "/api/tenant/items/" + UUID.randomUUID() + "/move", "{\"sectionId\":\"%s\",\"position\":0}".formatted(s)))
                .hasStatus(404);
        assertThat(api.delete(admin, "/api/tenant/items/" + UUID.randomUUID())).hasStatus(404);
    }
}
