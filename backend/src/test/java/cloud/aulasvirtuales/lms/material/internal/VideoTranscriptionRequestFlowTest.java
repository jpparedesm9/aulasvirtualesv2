package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.media.internal.videoservice.VideoKnowledgeJobs;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;

/**
 * Transcripción bajo demanda (brief 2026-10-27): {@code POST /items/{itemId}/knowledge/request} solo para editores (202, nunca se cachea,
 * solo {@code arev} y {@code status}) y el recorrido completo: subida sin análisis → READY → petición → en cola → aviso del servicio →
 * ingesta → {@code hasKnowledge}.
 */
@Import(MaterialFlowSupport.MemoryStorage.class)
@ExtendWith(OutputCaptureExtension.class)
class VideoTranscriptionRequestFlowTest extends VideoServiceFlowSupport {

    static final String SAMPLE_ID = "vid_01J9ZX4Y7Q8R2K5M3N6P0T1V2W";

    @Autowired VideoKnowledgeJobs jobs;

    String request(String itemId) { return "/api/tenant/items/" + itemId + "/knowledge/request"; }

    static String resource(String name) {
        try (InputStream in = VideoTranscriptionRequestFlowTest.class.getResourceAsStream("/videoservice/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Ítem VIDEO_SERVICE READY sin análisis (el servicio rechazó el bloque {@code analysis} al crear). */
    String readyItemWithoutAnalysis(String sectionId) {
        service.rejectAnalysis(403, "ANALYSIS_NOT_ENABLED");
        String item = serviceVideoItem(sectionId, "clase.mp4", 10);
        String vid = serviceIdOf(item);
        service.simulateUpload(vid);
        service.setStatus(vid, "ready", 120.0, 100L);
        assertThat(completeServiceVideoWithoutUpload(item, null)).hasStatusOk();
        return item;
    }

    String analysisColumn(String vid, String column) {
        AtomicReference<String> out = new AtomicReference<>();
        tenantSql(jdbc -> out.set(jdbc.queryForObject("SELECT " + column + "::text FROM media_video WHERE external_id = ?", String.class, vid)));
        return out.get();
    }

    @Test
    void editorGets202NoStoreAndOnlyArevAndStatus() throws Exception {
        String item = readyItemWithoutAnalysis(section("Vídeos"));
        var r = api.post(teacher, request(item), "");
        assertThat(r).hasStatus(202);
        assertThat(r.getResponse().getHeader("Cache-Control")).contains("no-store");
        assertThat(TenantApi.<Integer>json(r, "$.arev")).isEqualTo(1);
        assertThat(TenantApi.<String>json(r, "$.status")).isEqualTo("queued");
        assertThat(r.getResponse().getContentAsString()).doesNotContain("analysisId").doesNotContain("van_");
        assertThat(service.count("POST", "/v1/videos/" + serviceIdOf(item) + "/analysis")).isEqualTo(1);
    }

    @Test
    void emptyJsonBodyAndExplicitReanalyzeAreAccepted() {
        String item = readyItemWithoutAnalysis(section("Vídeos"));
        assertThat(api.post(teacher, request(item), "{}")).hasStatus(202);
        assertThat(api.post(teacher, request(item), "{\"reanalyze\":false}")).hasStatus(202);
        var again = api.post(teacher, request(item), "{\"reanalyze\":true}");
        assertThat(again).hasStatus(202);
        assertThat(TenantApi.<Integer>json(again, "$.arev")).isEqualTo(1);   // el análisis sigue en cola: el servicio devuelve el mismo arev
    }

    @Test
    void studentIs403AndNothingIsAskedOfTheService() {
        String s = section("Vídeos");
        String item = readyItemWithoutAnalysis(s);
        publishSection(s);
        publishItem(item);
        assertThat(api.post(student, request(item), "")).hasStatus(403);
        assertThat(service.count("POST", "/v1/videos/" + serviceIdOf(item) + "/analysis")).isZero();
    }

    @Test
    void hiddenCourseIs404ForStudentAndUnknownItemIs404() {
        String s = section("Vídeos");
        String item = readyItemWithoutAnalysis(s);
        publishSection(s);
        publishItem(item);
        assertThat(api.patch(admin, "/api/tenant/courses/" + courseId, "{\"visible\":false}")).hasStatusOk();
        assertThat(api.post(student, request(item), "")).hasStatus(404);
        assertThat(api.post(teacher, request(java.util.UUID.randomUUID().toString()), "")).hasStatus(404);
        assertThat(api.post(teacher, request(link(s, "Enlace", "https://example.com/x")), "")).hasStatus(404);
    }

    @Test
    void fullFlowFromUploadWithoutAnalysisToHasKnowledge(CapturedOutput output) throws Exception {
        String item = readyItemWithoutAnalysis(section("Vídeos"));
        String vid = serviceIdOf(item);
        assertThat(analysisColumn(vid, "analysis_status")).isEqualTo("none");
        assertThat(itemVideo(item, "analysisStatus")).isEqualTo("none");
        assertThat(itemVideo(item, "hasKnowledge")).isEqualTo(false);

        var r = api.post(teacher, request(item), "");
        assertThat(r).hasStatus(202);
        int arev = TenantApi.<Integer>json(r, "$.arev");
        assertThat(analysisColumn(vid, "analysis_status")).isEqualTo("queued");
        assertThat(itemVideo(item, "analysisStatus")).isEqualTo("queued");

        // el servicio termina: artefactos publicados y aviso firmado; la ingesta (tarea periódica) lo recoge
        String knowledge = resource("knowledge.sample.json").replace(SAMPLE_ID, vid).replace("\"arev\": 1", "\"arev\": " + arev);
        String chunks = resource("chunks.sample.jsonl").replace(SAMPLE_ID, vid).replace(":a1:", ":a" + arev + ":").replace("\"arev\": 1", "\"arev\": " + arev);
        service.setKnowledge(vid, arev, knowledge, chunks, resource("knowledge.sample.md"));
        assertThat(postWebhook("video.analysis_ready", vid, null)).hasStatusOk();
        assertThat(itemVideo(item, "analysisStatus")).isEqualTo("ready");
        assertThat(itemVideo(item, "hasKnowledge")).isEqualTo(false);   // ingesta pendiente

        assertThat(TenantContext.runAs(t.tenantId(), () -> jobs.tick())).isEqualTo(1);
        assertThat(itemVideo(item, "hasKnowledge")).isEqualTo(true);
        assertThat(itemVideo(item, "analysisStatus")).isEqualTo("ready");

        // ni la respuesta ni los registros llevan el id del análisis
        assertThat(r.getResponse().getContentAsString()).doesNotContain("van_");
        assertThat(output.getAll()).doesNotContain("van_01J9ZX4Y7Q8R2K5M3N6P0T1V2W");
    }

    @Test
    void reanalyzeFalseIsRefusedOnAReadyVideoAndTrueAsksForANewRevision() {
        String item = readyItemWithoutAnalysis(section("Vídeos"));
        String vid = serviceIdOf(item);
        assertThat(api.post(teacher, request(item), "")).hasStatus(202);
        service.setKnowledge(vid, 1, resource("knowledge.sample.json").replace(SAMPLE_ID, vid), resource("chunks.sample.jsonl").replace(SAMPLE_ID, vid),
                resource("knowledge.sample.md"));
        assertThat(postWebhook("video.analysis_ready", vid, null)).hasStatusOk();
        assertThat(itemVideo(item, "analysisStatus")).isEqualTo("ready");

        assertThat(api.post(teacher, request(item), "{\"reanalyze\":false}")).hasStatus(409).bodyJson().extractingPath("$.code").isEqualTo("VIDEO_ANALYSIS_EXISTS");
        assertThat(api.post(teacher, request(item), "")).hasStatus(409);

        var again = api.post(teacher, request(item), "{\"reanalyze\":true}");
        assertThat(again).hasStatus(202);
        assertThat(TenantApi.<Integer>json(again, "$.arev")).isEqualTo(2);
        assertThat(itemVideo(item, "analysisStatus")).isEqualTo("queued");
    }

    @Test
    void studentsDoNotSeeTheAnalysisStatus() {
        String s = section("Vídeos");
        String item = readyItemWithoutAnalysis(s);
        publishSection(s);
        publishItem(item);
        assertThat(api.post(teacher, request(item), "")).hasStatus(202);
        List<Object> seen = TenantApi.json(getMaterial(student, false), "$.sections[*].items[?(@.id=='" + item + "')].video.analysisStatus");
        assertThat(seen).containsOnlyNulls().hasSize(1);
        assertThat(itemVideo(item, "analysisStatus")).isEqualTo("queued");   // el docente sí
    }
}
