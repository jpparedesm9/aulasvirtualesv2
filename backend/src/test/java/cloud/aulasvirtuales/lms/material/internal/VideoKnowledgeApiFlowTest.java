package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.TenantApi;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

/**
 * API del conocimiento del vídeo (spec VIDEO_SERVICE §3.9): misma visibilidad que la reproducción, Markdown solo para editores e
 * insignia {@code video.hasKnowledge} en el material. El conocimiento se siembra con SQL de la aplicación (RLS) como lo deja la ingesta.
 */
@Import(MaterialFlowSupport.MemoryStorage.class)
class VideoKnowledgeApiFlowTest extends VideoServiceFlowSupport {

    static final String SUMMARY = "{\"oneLine\":\"Fracciones equivalentes\",\"paragraph\":\"Un párrafo.\",\"detailed\":\"Detalle.\"}";
    static final String CHAPTERS = "[{\"index\":1,\"title\":\"Introducción\",\"startSec\":0,\"endSec\":60.5},{\"index\":2,\"title\":\"Ejemplos\",\"startSec\":60.5,\"endSec\":120}]";
    static final String CONCEPTS = "[{\"term\":\"Fracción\",\"definition\":\"Parte de un todo\",\"firstSeenSec\":12.5}]";
    static final String QUESTIONS = "[{\"question\":\"¿Qué es una fracción?\",\"sec\":30}]";
    static final String TRANSCRIPT = "{\"segments\":[{\"start\":0,\"end\":4.25,\"text\":\"Hola a todos\"}]}";

    String knowledge(String itemId) { return "/api/tenant/items/" + itemId + "/knowledge"; }

    String markdown(String itemId) { return knowledge(itemId) + "/markdown"; }

    /** Ítem VIDEO_SERVICE READY (subida + complete como el navegador). */
    String readyItem(String sectionId) {
        String item = serviceVideoItem(sectionId, "clase.mp4", 10);
        String vid = serviceIdOf(item);
        service.simulateUpload(vid);
        service.setStatus(vid, "ready", 120.0, 100L);
        assertThat(completeServiceVideoWithoutUpload(item, null)).hasStatusOk();
        return item;
    }

    UUID videoIdOf(String itemId) { return UUID.fromString(itemVideo(itemId, "videoId").toString()); }

    /** Conocimiento del vídeo del ítem, como lo deja la ingesta (markdown null = sin Markdown). */
    void seedKnowledge(String itemId, String md) {
        UUID video = videoIdOf(itemId);
        tenantSql(jdbc -> jdbc.update("""
                INSERT INTO media_video_knowledge (video_id, tenant_id, analysis_id, arev, language, output_language, duration_sec, summary,
                                                   chapters, concepts, highlights, questions, transcript, markdown)
                VALUES (?, ?, 'van_1', 2, 'es', 'es', 120.5, CAST(? AS jsonb), CAST(? AS jsonb), CAST(? AS jsonb), '[]', CAST(? AS jsonb),
                        CAST(? AS jsonb), ?)""", video, t.tenantId(), SUMMARY, CHAPTERS, CONCEPTS, QUESTIONS, TRANSCRIPT, md));
    }

    String publishedItemWithKnowledge() {
        String s = section("Vídeos");
        String item = readyItem(s);
        seedKnowledge(item, "# Clase\n\nTexto");
        publishSection(s);
        publishItem(item);
        return item;
    }

    @Test
    void knowledgeVisibleToStudentOfPublishedItem() {
        String item = publishedItemWithKnowledge();
        var r = api.get(student, knowledge(item));
        assertThat(r).hasStatusOk();
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("private").contains("max-age=300");
        assertThat(TenantApi.<String>json(r, "$.videoId")).isEqualTo(videoIdOf(item).toString());
        assertThat(TenantApi.<Integer>json(r, "$.arev")).isEqualTo(2);
        assertThat(TenantApi.<String>json(r, "$.language")).isEqualTo("es");
        assertThat(TenantApi.<String>json(r, "$.outputLanguage")).isEqualTo("es");
        assertThat(TenantApi.<Double>json(r, "$.durationSec")).isEqualTo(120.5);
        assertThat(TenantApi.<String>json(r, "$.summary.oneLine")).isEqualTo("Fracciones equivalentes");
        assertThat(TenantApi.<String>json(r, "$.summary.detailed")).isEqualTo("Detalle.");
        assertThat(TenantApi.<List<String>>json(r, "$.chapters[*].title")).containsExactly("Introducción", "Ejemplos");
        assertThat(TenantApi.<Double>json(r, "$.chapters[0].endSec")).isEqualTo(60.5);
        assertThat(TenantApi.<String>json(r, "$.concepts[0].term")).isEqualTo("Fracción");
        assertThat(TenantApi.<List<Object>>json(r, "$.highlights")).isEmpty();
        assertThat(TenantApi.<Integer>json(r, "$.questions[0].sec")).isEqualTo(30);
        assertThat(TenantApi.<String>json(r, "$.transcript.segments[0].text")).isEqualTo("Hola a todos");
        assertThat(TenantApi.<Boolean>json(r, "$.hasMarkdown")).isTrue();
        assertThat(TenantApi.body(r)).doesNotContain("van_1").doesNotContain("inputs");
    }

    @Test
    void knowledge404ForDraftToStudent() {
        String s = section("Vídeos");
        String item = readyItem(s);
        seedKnowledge(item, null);
        publishSection(s);                                                  // el ítem sigue en borrador
        assertThat(api.get(student, knowledge(item))).hasStatus(404);
        assertThat(api.get(outsider, knowledge(item)).getResponse().getStatus()).isIn(403, 404);
        var editor = api.get(teacher, knowledge(item));
        assertThat(editor).hasStatusOk();
        assertThat(TenantApi.<Boolean>json(editor, "$.hasMarkdown")).isFalse();
    }

    @Test
    void knowledge404WithoutKnowledgeOrForOtherItemKinds() {
        String s = section("Vídeos");
        String item = readyItem(s);
        assertThat(api.get(teacher, knowledge(item))).hasStatus(404);
        String yt = youtube(s, "https://youtu.be/dQw4w9WgXcQ");
        assertThat(api.get(teacher, knowledge(yt))).hasStatus(404);
        String link = link(s, "Enlace", "https://example.org");
        assertThat(api.get(teacher, knowledge(link))).hasStatus(404);
        assertThat(api.get(teacher, knowledge(UUID.randomUUID().toString()))).hasStatus(404);
    }

    @Test
    void markdownOnlyForEditors() {
        String item = publishedItemWithKnowledge();
        var r = api.get(teacher, markdown(item));
        assertThat(r).hasStatusOk();
        assertThat(r.getResponse().getContentType()).startsWith("text/markdown");
        assertThat(r.getResponse().getHeader("Content-Disposition")).startsWith("attachment");
        assertThat(r.getResponse().getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(TenantApi.body(r)).isEqualTo("# Clase\n\nTexto");
        assertThat(api.get(student, markdown(item))).hasStatus(403);

        String other = readyItem(section("Sin Markdown"));
        seedKnowledge(other, null);
        assertThat(api.get(teacher, markdown(other))).hasStatus(404);
    }

    @Test
    void hasKnowledgeFlagInMaterial() {
        String s = section("Vídeos");
        String with = readyItem(s);
        String without = readyItem(s);
        String yt = youtube(s, "https://youtu.be/dQw4w9WgXcQ");
        seedKnowledge(with, null);
        assertThat(itemVideo(with, "hasKnowledge")).isEqualTo(true);
        assertThat(itemVideo(without, "hasKnowledge")).isEqualTo(false);
        assertThat(itemVideo(yt, "hasKnowledge")).isEqualTo(false);

        publishSection(s);
        publishItem(with);
        var student = getMaterial(this.student, false);
        assertThat(TenantApi.<List<Object>>json(student, "$.sections[*].items[?(@.id=='" + with + "')].video.hasKnowledge")).containsExactly(true);
    }

    @Test
    void crossTenantIs404() {
        String item = publishedItemWithKnowledge();
        TestFixtures.ProvisionedTenant other = fixtures.provision("kno");
        TenantApi otherApi = new TenantApi(mvc, other.host());
        String otherAdmin = otherApi.login(other.adminEmail(), other.adminPassword());
        assertThat(otherApi.get(otherAdmin, knowledge(item))).hasStatus(404);
        assertThat(otherApi.get(otherAdmin, markdown(item))).hasStatus(404);
    }
}
