package cloud.aulasvirtuales.lms.media.internal;

import cloud.aulasvirtuales.lms.media.YouTubeLink;
import java.util.Optional;

/** Título de un vídeo de YouTube; vacío si no se puede obtener (nunca lanza). */
interface YouTubeTitles {
    Optional<String> title(YouTubeLink link);
}
