package cloud.aulasvirtuales.lms.material.internal;

import cloud.aulasvirtuales.lms.material.ItemBlock;
import cloud.aulasvirtuales.lms.material.ItemKind;
import cloud.aulasvirtuales.lms.material.PublicationStatus;
import cloud.aulasvirtuales.lms.material.internal.domain.CourseItem;
import cloud.aulasvirtuales.lms.material.internal.domain.CourseSection;
import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.PlaybackUrl;
import cloud.aulasvirtuales.lms.media.TusUpload;
import cloud.aulasvirtuales.lms.media.UploadGrant;
import cloud.aulasvirtuales.lms.media.VideoKnowledge;
import cloud.aulasvirtuales.lms.media.VideoKnowledgeView;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import cloud.aulasvirtuales.lms.media.VideoView;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** Vistas JSON del material (la API las devuelve tal cual). Agrupa las consultas de archivos y vídeos para no hacer N+1. */
@Component
public class MaterialViews {

    public record FileInfo(UUID assetId, String filename, String contentType, long sizeBytes) { }
    public record LinkInfo(String url) { }
    /** {@code analysisStatus}: {@code none|queued|running|ready|failed} solo para VIDEO_SERVICE, {@code null} en los demás proveedores y para quien no puede editar. {@code hasKnowledge}: el vídeo (del servicio de vídeo) tiene transcripción y resumen (insignia «Transcrito», spec VIDEO_SERVICE §3.9). */
    public record VideoInfo(UUID videoId, MediaProvider provider, String externalId, VideoStatus status, Integer durationSeconds,
                            String thumbnailUrl, String embedUrl, boolean hasKnowledge, String analysisStatus,
                            List<String> subtitleLanguages, boolean storyboard) { }
    public record ItemView(UUID id, UUID sectionId, ItemKind kind, ItemBlock block, String title, int position, PublicationStatus status, Instant publishAt,
                           boolean visibleToStudents, FileInfo file, LinkInfo link, VideoInfo video, boolean publishWhenReady,
                           boolean requiredForCertificate) { }
    public record SectionView(UUID id, String title, String summary, int position, PublicationStatus status, Instant publishAt,
                              boolean visibleToStudents, List<ItemView> items) { }
    public record CourseMaterialView(UUID courseId, boolean canEdit, List<SectionView> sections) { }

    /**
     * Respuesta de POST …/video-uploads (contrato con el frontend), discriminada por {@code provider}. BUNNY: {@code videoId} es el GUID de
     * Bunny (cabecera TUS VideoId) y {@code expire} está en segundos. S3: PUT prefirmado ({@code uploadUrl} + {@code headers}) hasta
     * {@code expiresAt}, y luego POST …/video-upload/complete. VIDEO_SERVICE: igual que S3 (PUT prefirmado al bucket del servicio), con
     * {@code videoId} = id remoto y sin {@code assetId}. Los campos del otro proveedor van nulos.
     */
    public record VideoUploadTicket(String provider, UUID itemId, String videoId, String libraryId, String endpoint, String signature, Long expire,
                                    String collectionId, UUID assetId, String uploadUrl, Map<String, String> headers, Instant expiresAt) {
        public static VideoUploadTicket of(UUID itemId, TusUpload t) {
            return new VideoUploadTicket("BUNNY", itemId, t.videoId(), t.libraryId(), t.endpoint(), t.signature(), t.expire(), t.collectionId(),
                    null, null, null, null);
        }

        public static VideoUploadTicket s3(UUID itemId, UploadTicket u) {
            return new VideoUploadTicket("S3", itemId, null, null, null, null, null, null, u.assetId(), u.uploadUrl(), u.headers(), u.expiresAt());
        }

        /** VIDEO_SERVICE: {@code videoId} es el id remoto ({@code vid_…}); PUT a {@code uploadUrl} con {@code headers} exactas hasta {@code expiresAt}. */
        public static VideoUploadTicket videoService(UUID itemId, String videoId, UploadGrant g) {
            return new VideoUploadTicket("VIDEO_SERVICE", itemId, videoId, null, null, null, null, null, null, g.url(), g.headers(), g.expiresAt());
        }

        /** La URL prefirmada y la firma TUS nunca acaban en un log. */
        @Override
        public String toString() {
            return "VideoUploadTicket[provider=" + provider + ", itemId=" + itemId + ", videoId=" + videoId + ", uploadUrl="
                    + (uploadUrl == null ? null : "****") + ", signature=" + (signature == null ? null : "****") + ", expiresAt=" + expiresAt + "]";
        }
    }

    /**
     * Reproducción: {@code iframe} (Bunny firmado 15 min, YouTube y el servicio de vídeo, en {@code embedUrl}) o {@code file} (S3: GET
     * prefirmado de 1 h en {@code url}, para un {@code <video>} nativo). {@code embedUrl} se conserva para los clientes anteriores.
     * {@code protocol} ({@code bunny|youtube|video-service}) lo fija el iframe; {@code base} y {@code playerOrigin} solo con
     * {@code video-service}. Los campos nulos se omiten o llegan como null: los clientes anteriores los ignoran.
     */
    public record PlaybackView(String type, String protocol, String embedUrl, String base, String playerOrigin, String url, Instant expiresAt) {
        public static PlaybackView iframe(PlaybackUrl p) {
            return new PlaybackView("iframe", p.protocol(), p.embedUrl(), p.base(), p.playerOrigin(), null, p.expiresAt());
        }
        public static PlaybackView file(String url, Instant expiresAt) { return new PlaybackView("file", null, null, null, null, url, expiresAt); }
    }

    /**
     * Conocimiento de un vídeo (GET …/items/{itemId}/knowledge, spec VIDEO_SERVICE §3.9). {@code videoId} es el id local del vídeo (el
     * mismo que {@code VideoInfo.videoId}); los bloques salen tal cual de {@code knowledge.json} y se muestran como texto plano.
     */
    public record VideoKnowledgeDto(UUID videoId, int arev, String language, String outputLanguage, double durationSec, JsonNode summary,
                                    JsonNode chapters, JsonNode concepts, JsonNode highlights, JsonNode questions, JsonNode transcript,
                                    boolean hasMarkdown) {
        public static VideoKnowledgeDto of(VideoKnowledgeView k) {
            return new VideoKnowledgeDto(k.videoId(), k.arev(), k.language(), k.outputLanguage(), k.durationSec(), k.summary(), k.chapters(),
                    k.concepts(), k.highlights(), k.questions(), k.transcript(), k.hasMarkdown());
        }
    }

    /**
     * Un acierto de GET …/courses/{courseId}/videos/search: el ítem visible que contiene el vídeo, el chunk ({@code chunkId} del servicio,
     * {@code kind}, {@code chapter} o null), su tramo en segundos, {@code snippet} (≤ 300 caracteres) y {@code score} (coseno, 3 decimales).
     */
    public record VideoSearchHit(UUID itemId, String itemTitle, String chunkId, String kind, Integer chapter, double startSec, double endSec,
                                 String snippet, double score) { }

    private final Assets assets;
    private final Videos videos;
    private final VideoKnowledge knowledge;

    public MaterialViews(Assets assets, Videos videos, VideoKnowledge knowledge) {
        this.assets = assets;
        this.videos = videos;
        this.knowledge = knowledge;
    }

    /** Curso completo; con {@code studentView} solo queda lo que un estudiante ve en {@code now} (más las unidades programadas a futuro, como marcador bloqueado sin ítems). */
    public CourseMaterialView course(UUID courseId, boolean canEdit, List<CourseSection> sections, List<CourseItem> items,
                                     boolean studentView, Instant now) {
        Refs refs = refs(items);
        Map<UUID, List<CourseItem>> bySection = new HashMap<>();
        for (CourseItem i : items) bySection.computeIfAbsent(i.getSectionId(), k -> new ArrayList<>()).add(i);
        List<SectionView> out = new ArrayList<>();
        for (CourseSection s : sections) {
            boolean sectionLive = s.liveAt(now);
            if (studentView && !sectionLive) {
                // Unidad programada a futuro: marcador bloqueado (sin ítems ni resumen: solo título y fecha) para mostrar «Se abre el …»;
                // el borrador nunca se emite.
                if (s.getStatus() == PublicationStatus.SCHEDULED && s.getPublishAt() != null && s.getPublishAt().isAfter(now))
                    out.add(new SectionView(s.getId(), s.getTitle(), "", s.getPosition(), s.getStatus(), s.getPublishAt(), false, List.of()));
                continue;
            }
            List<ItemView> views = new ArrayList<>();
            for (CourseItem i : bySection.getOrDefault(s.getId(), List.of())) {
                boolean live = sectionLive && i.liveAt(now);
                if (studentView && !live) continue;
                views.add(item(i, live, refs, canEdit && !studentView));
            }
            out.add(new SectionView(s.getId(), s.getTitle(), s.getSummary(), s.getPosition(), s.getStatus(), s.getPublishAt(), sectionLive, views));
        }
        return new CourseMaterialView(courseId, canEdit && !studentView, out);
    }

    public SectionView section(CourseSection s, List<CourseItem> items, Instant now) {
        Refs refs = refs(items);
        boolean live = s.liveAt(now);
        return new SectionView(s.getId(), s.getTitle(), s.getSummary(), s.getPosition(), s.getStatus(), s.getPublishAt(), live,
                items.stream().map(i -> item(i, live && i.liveAt(now), refs)).toList());
    }

    public ItemView item(CourseItem i, CourseSection s, Instant now) {
        return item(i, s.liveAt(now) && i.liveAt(now), refs(List.of(i)));
    }

    private record Refs(Map<UUID, AssetView> assets, Map<UUID, VideoView> videos, Set<UUID> withKnowledge) { }

    /** Una consulta por tipo de referencia (archivos, vídeos y, solo si hay vídeos del servicio, su conocimiento): nunca N+1. */
    private Refs refs(List<CourseItem> items) {
        List<UUID> assetIds = items.stream().map(CourseItem::getAssetId).filter(Objects::nonNull).toList();
        List<UUID> videoIds = items.stream().map(CourseItem::getVideoId).filter(Objects::nonNull).toList();
        Map<UUID, VideoView> found = videos.findAll(videoIds);
        List<UUID> serviceIds = found.values().stream().filter(v -> v.provider() == MediaProvider.VIDEO_SERVICE).map(VideoView::id).toList();
        return new Refs(assets.findAll(assetIds), found, serviceIds.isEmpty() ? Set.of() : knowledge.withKnowledge(serviceIds));
    }

    private static ItemView item(CourseItem i, boolean visible, Refs refs) { return item(i, visible, refs, true); }

    /** {@code showAnalysis}: el estado del análisis solo lo ven quienes pueden editar (null para el resto). */
    private static ItemView item(CourseItem i, boolean visible, Refs refs, boolean showAnalysis) {
        FileInfo file = null;
        LinkInfo link = null;
        VideoInfo video = null;
        switch (i.getKind()) {
            case FILE -> {
                AssetView a = refs.assets().get(i.getAssetId());
                if (a != null) file = new FileInfo(a.id(), a.originalFilename(), a.contentType(), a.sizeBytes());
            }
            case LINK -> link = new LinkInfo(i.getLinkUrl());
            case VIDEO -> {
                VideoView v = refs.videos().get(i.getVideoId());
                if (v != null) video = new VideoInfo(v.id(), v.provider(), v.externalId(), v.status(), v.durationSeconds(), v.thumbnailUrl(), v.embedUrl(),
                        refs.withKnowledge().contains(v.id()), showAnalysis ? v.analysisStatus() : null, v.subtitleLanguages(), v.storyboard());
            }
            case PAGE, FORUM, ASSIGNMENT, QUIZ, SCORM -> { }
        }
        return new ItemView(i.getId(), i.getSectionId(), i.getKind(), i.getBlock(), i.getTitle(), i.getPosition(), i.getStatus(), i.getPublishAt(),
                visible, file, link, video, i.isPublishWhenReady(), i.isRequiredForCertificate());
    }
}
