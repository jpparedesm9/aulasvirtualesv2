package cloud.aulasvirtuales.lms.material.internal.web;

import cloud.aulasvirtuales.lms.material.QuotaView;
import cloud.aulasvirtuales.lms.material.internal.MaterialService;
import cloud.aulasvirtuales.lms.material.internal.MaterialService.KnowledgeMarkdown;
import cloud.aulasvirtuales.lms.material.internal.MaterialViews.CourseMaterialView;
import cloud.aulasvirtuales.lms.material.internal.MaterialViews.ItemView;
import cloud.aulasvirtuales.lms.material.internal.MaterialViews.PlaybackView;
import cloud.aulasvirtuales.lms.material.internal.MaterialViews.SectionView;
import cloud.aulasvirtuales.lms.material.internal.MaterialViews.VideoKnowledgeDto;
import cloud.aulasvirtuales.lms.material.internal.MaterialViews.VideoSearchHit;
import cloud.aulasvirtuales.lms.material.internal.MaterialViews.VideoUploadTicket;
import cloud.aulasvirtuales.lms.media.AnalysisRequested;
import cloud.aulasvirtuales.lms.material.internal.web.MaterialRequests.CreateItem;
import cloud.aulasvirtuales.lms.material.internal.web.MaterialRequests.CreateSection;
import cloud.aulasvirtuales.lms.material.internal.web.MaterialRequests.CompleteVideoUpload;
import cloud.aulasvirtuales.lms.material.internal.web.MaterialRequests.CreateVideoUpload;
import cloud.aulasvirtuales.lms.material.internal.web.MaterialRequests.MoveItem;
import cloud.aulasvirtuales.lms.material.internal.web.MaterialRequests.MoveSection;
import cloud.aulasvirtuales.lms.material.internal.web.MaterialRequests.PatchItem;
import cloud.aulasvirtuales.lms.material.internal.web.MaterialRequests.PatchSection;
import cloud.aulasvirtuales.lms.material.internal.web.MaterialRequests.PlaybackReport;
import cloud.aulasvirtuales.lms.material.internal.web.MaterialRequests.RequestKnowledge;
import cloud.aulasvirtuales.lms.material.internal.web.MaterialRequests.RequestUpload;
import cloud.aulasvirtuales.lms.material.internal.web.MaterialRequests.SetPublication;
import cloud.aulasvirtuales.lms.material.internal.web.MaterialRequests.SetPublishWhenReady;
import cloud.aulasvirtuales.lms.material.internal.web.MaterialRequests.SetRequiredForCertificate;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Material del curso. La autorización depende del nodo del curso: la comprueba el servicio (MaterialAccess). */
@RestController
@RequestMapping("/api/tenant")
public class MaterialController {

    private final MaterialService material;

    public MaterialController(MaterialService material) {
        this.material = material;
    }

    /** {@code view=student}: el editor ve exactamente lo que vería un estudiante («Ver como estudiante»). */
    @GetMapping("/courses/{courseId}/material")
    public CourseMaterialView material(@PathVariable UUID courseId, @RequestParam(required = false) String view) {
        return material.material(courseId, "student".equals(view));
    }

    @PostMapping("/courses/{courseId}/sections")
    @ResponseStatus(HttpStatus.CREATED)
    public SectionView createSection(@PathVariable UUID courseId, @Valid @RequestBody CreateSection b) {
        return material.createSection(courseId, b.title(), b.summary());
    }

    @PatchMapping("/sections/{sectionId}")
    public SectionView patchSection(@PathVariable UUID sectionId, @Valid @RequestBody PatchSection b) {
        return material.updateSection(sectionId, b.title(), b.summary());
    }

    @DeleteMapping("/sections/{sectionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteSection(@PathVariable UUID sectionId) {
        material.deleteSection(sectionId);
    }

    @PostMapping("/sections/{sectionId}/move")
    public SectionView moveSection(@PathVariable UUID sectionId, @Valid @RequestBody MoveSection b) {
        return material.moveSection(sectionId, b.position());
    }

    @PostMapping("/sections/{sectionId}/items")
    @ResponseStatus(HttpStatus.CREATED)
    public ItemView createItem(@PathVariable UUID sectionId, @Valid @RequestBody CreateItem b) {
        return switch (b.kind()) {
            case LINK -> material.createLink(sectionId, b.title(), b.url(), b.block());
            case VIDEO -> material.createYouTube(sectionId, b.title(), b.url(), b.block());
            case FILE -> material.createFile(sectionId, b.title(), b.assetId(), b.block());
            case PAGE -> throw new DomainException(ErrorCode.VALIDATION);     // las páginas llegan en la fase 3
            case FORUM, ASSIGNMENT, QUIZ, SCORM -> throw new DomainException(ErrorCode.VALIDATION);    // las actividades se crean desde su módulo (forum, assignment, quiz, scorm)
        };
    }

    /** {@code disposition=inline} solo se respeta para tipos seguros (PDF, imágenes rasterizadas, texto, audio). */
    @GetMapping("/items/{itemId}/file")
    public ResponseEntity<Map<String, String>> file(@PathVariable UUID itemId, @RequestParam(defaultValue = "attachment") String disposition) {
        String url = material.fileUrl(itemId, "inline".equals(disposition));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("url", url));
    }

    @PatchMapping("/items/{itemId}")
    public ItemView patchItem(@PathVariable UUID itemId, @Valid @RequestBody PatchItem b) {
        return material.updateItem(itemId, b.title(), b.url());
    }

    @DeleteMapping("/items/{itemId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteItem(@PathVariable UUID itemId) {
        material.deleteItem(itemId);
    }

    @PostMapping("/items/{itemId}/move")
    public ItemView moveItem(@PathVariable UUID itemId, @Valid @RequestBody MoveItem b) {
        return material.moveItem(itemId, b.sectionId(), b.position(), b.block());
    }

    @PutMapping("/sections/{sectionId}/publication")
    public SectionView sectionPublication(@PathVariable UUID sectionId, @Valid @RequestBody SetPublication b) {
        return material.setSectionPublication(sectionId, b.status(), b.publishAt());
    }

    @PutMapping("/items/{itemId}/publication")
    public ItemView itemPublication(@PathVariable UUID itemId, @Valid @RequestBody SetPublication b) {
        return material.setItemPublication(itemId, b.status(), b.publishAt());
    }

    @PutMapping("/items/{itemId}/publish-when-ready")
    public ItemView publishWhenReady(@PathVariable UUID itemId, @Valid @RequestBody SetPublishWhenReady b) {
        return material.setPublishWhenReady(itemId, b.enabled());
    }

    @PutMapping("/items/{itemId}/required-for-certificate")
    public ItemView requiredForCertificate(@PathVariable UUID itemId, @Valid @RequestBody SetRequiredForCertificate b) {
        return material.setRequiredForCertificate(itemId, b.required());
    }

    @PostMapping("/courses/{courseId}/material/uploads")
    @ResponseStatus(HttpStatus.CREATED)
    public UploadTicket requestUpload(@PathVariable UUID courseId, @Valid @RequestBody RequestUpload b) {
        return material.requestFileUpload(courseId, b.filename(), b.contentType(), b.sizeBytes());
    }

    /** Union discriminated by {@code provider} (VIDEO_SERVICE or S3 depending on the institution). It carries a signed URL: never cached. */
    @PostMapping("/courses/{courseId}/material/video-uploads")
    public ResponseEntity<VideoUploadTicket> videoUpload(@PathVariable UUID courseId, @Valid @RequestBody CreateVideoUpload b) {
        VideoUploadTicket ticket = material.createVideoUpload(courseId, b.sectionId(), b.title(), b.filename(), b.sizeBytes(), b.contentType(),
                b.durationSeconds(), b.block());
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(ticket);
    }

    /** S3 y VIDEO_SERVICE: el navegador terminó el PUT; S3 comprueba el objeto y queda READY (ADR-0028); el servicio pasa a PROCESSING. */
    @PostMapping("/items/{itemId}/video-upload/complete")
    public ResponseEntity<ItemView> completeVideoUpload(@PathVariable UUID itemId, @RequestBody(required = false) @Valid CompleteVideoUpload b) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(material.completeVideoUpload(itemId, b == null ? null : b.durationSeconds()));
    }

    @PostMapping("/items/{itemId}/video-upload/renew")
    public ResponseEntity<VideoUploadTicket> renewVideoUpload(@PathVariable UUID itemId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(material.renewVideoUpload(itemId));
    }

    @GetMapping("/courses/{courseId}/material/quota")
    public QuotaView quota(@PathVariable UUID courseId) {
        return material.courseQuota(courseId);
    }

    /** Signed URL (video service or S3): never cached (neither in the browser nor in the BFF). */
    @GetMapping("/items/{itemId}/playback")
    public ResponseEntity<PlaybackView> playback(@PathVariable UUID itemId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(material.playback(itemId));
    }

    /** Conocimiento del vídeo (transcripción, resumen, capítulos…): misma visibilidad que la reproducción; 404 si no lo hay. */
    @GetMapping("/items/{itemId}/knowledge")
    public ResponseEntity<VideoKnowledgeDto> knowledge(@PathVariable UUID itemId) {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)).cachePrivate()).body(material.knowledge(itemId));
    }

    /** Markdown del análisis, como descarga (nunca se renderiza): solo editores del curso. */
    @GetMapping("/items/{itemId}/knowledge/markdown")
    public ResponseEntity<String> knowledgeMarkdown(@PathVariable UUID itemId) {
        KnowledgeMarkdown md = material.knowledgeMarkdown(itemId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(new MediaType("text", "markdown", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(md.title() + ".md", StandardCharsets.UTF_8).build().toString())
                .body(md.markdown());
    }

    /** Pide la transcripción del vídeo del ítem al servicio (solo editores). 202 con {arev, status}; nunca se cachea. */
    @PostMapping("/items/{itemId}/knowledge/request")
    public ResponseEntity<AnalysisRequested> requestKnowledge(@PathVariable UUID itemId, @RequestBody(required = false) @Valid RequestKnowledge b) {
        boolean reanalyze = b != null && Boolean.TRUE.equals(b.reanalyze());
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(material.requestVideoTranscription(itemId, reanalyze));
    }

    /** Pósters firmados de los vídeos del servicio, por id de ítem: aparte del material porque el token autoriza todo el vídeo. Nunca se cachea. */
    @GetMapping("/courses/{courseId}/material/video-posters")
    public ResponseEntity<Map<String, Map<UUID, String>>> videoPosters(@PathVariable UUID courseId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("posters", material.videoPosters(courseId)));
    }

    /** Búsqueda por significado en los vídeos del curso visibles para quien pregunta; 503 VIDEO_SEARCH_NOT_READY si aún no se puede. */
    @GetMapping("/courses/{courseId}/videos/search")
    public List<VideoSearchHit> searchVideos(@PathVariable UUID courseId, @RequestParam(required = false) String q,
                                             @RequestParam(required = false) Integer limit) {
        return material.searchVideos(courseId, q, limit);
    }

    /** Arranque y cortes de una reproducción S3: registro y contadores (sin base de datos). */
    @PostMapping("/items/{itemId}/playback/report")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void playbackReport(@PathVariable UUID itemId, @Valid @RequestBody PlaybackReport b) {
        material.reportPlayback(itemId, b.startupMs(), b.stalls(), b.playedSeconds());
    }
}
