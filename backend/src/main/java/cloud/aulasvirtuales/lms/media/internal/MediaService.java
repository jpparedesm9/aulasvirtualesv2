package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.VideoView;
import cloud.aulasvirtuales.lms.media.Videos;
import cloud.aulasvirtuales.lms.media.YouTubeLink;
import cloud.aulasvirtuales.lms.media.internal.domain.MediaVideo;
import cloud.aulasvirtuales.lms.media.internal.repo.MediaVideoRepository;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class MediaService implements Videos {

    static final String FALLBACK_TITLE = "Vídeo de YouTube";
    private static final int MAX_TITLE = 255;
    private static final Pattern CONTROL = Pattern.compile("\\p{Cc}");

    private final MediaVideoRepository videos;
    private final YouTubeTitles titles;

    public MediaService(MediaVideoRepository videos, YouTubeTitles titles) {
        this.videos = videos;
        this.titles = titles;
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public YouTubeLink parseYouTube(String url) {
        return YouTubeLinks.parse(url).orElseThrow(() -> new DomainException(ErrorCode.LINK_INVALID, abbreviate(url)));
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public String youTubeTitle(YouTubeLink link) {
        return titles.title(link).orElse(FALLBACK_TITLE);
    }

    @Override
    public VideoView createYouTube(YouTubeLink link, String title, UUID createdBy) {
        String name = title == null || title.isBlank() ? FALLBACK_TITLE : truncate(title.strip());
        return view(videos.save(MediaVideo.youTube(UUID.randomUUID(), link, name, createdBy)));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<VideoView> find(UUID videoId) {
        return videos.findById(videoId).map(MediaService::view);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, VideoView> findAll(Collection<UUID> videoIds) {
        if (videoIds.isEmpty()) return Map.of();
        return videos.findAllById(videoIds).stream().map(MediaService::view).collect(Collectors.toMap(VideoView::id, Function.identity()));
    }

    @Override
    public void delete(UUID videoId) {
        videos.findById(videoId).ifPresent(videos::delete);
    }

    static VideoView view(MediaVideo v) {
        String embed = v.getProvider() == MediaProvider.YOUTUBE ? new YouTubeLink(v.getExternalId()).embedUrl() : null;
        return new VideoView(v.getId(), v.getProvider(), v.getExternalId(), v.getTitle(), v.getStatus(), v.getDurationSeconds(),
                v.getSizeBytes(), v.getThumbnailUrl(), embed);
    }

    /** Recorta a 255 puntos de código (nunca parte un par sustituto). */
    static String truncate(String s) {
        return s.codePointCount(0, s.length()) > MAX_TITLE ? s.substring(0, s.offsetByCodePoints(0, MAX_TITLE)) : s;
    }

    /** Para mensajes y logs: sin caracteres de control y a 80 puntos de código como máximo. */
    static String abbreviate(String url) {
        if (url == null) return "";
        String clean = CONTROL.matcher(url).replaceAll(" ");
        return clean.codePointCount(0, clean.length()) > 80 ? clean.substring(0, clean.offsetByCodePoints(0, 80)) + "…" : clean;
    }
}
