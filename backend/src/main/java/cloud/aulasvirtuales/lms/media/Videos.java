package cloud.aulasvirtuales.lms.media;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** API del módulo media. En la fase 2 se amplía con la subida TUS a Bunny, el refresco de estado y la URL firmada. */
public interface Videos {
    /** Valida el enlace (hosts youtube.com, www., m., youtu.be; id de 11 caracteres). 422 LINK_INVALID si no lo es. */
    YouTubeLink parseYouTube(String url);
    /** Título por oEmbed (sin transacción, ≤ 3 s) o {@code "Vídeo de YouTube"} si no se puede obtener. */
    String youTubeTitle(YouTubeLink link);
    /** Registra un vídeo de YouTube (READY, sin cuota). Título en blanco = título por defecto. */
    VideoView createYouTube(YouTubeLink link, String title, UUID createdBy);
    Optional<VideoView> find(UUID videoId);
    Map<UUID, VideoView> findAll(Collection<UUID> videoIds);
    /** Borra el registro (en la fase 2 también el vídeo remoto de Bunny, con reintentos). */
    void delete(UUID videoId);
}
