package cloud.aulasvirtuales.lms.media;

import java.util.regex.Pattern;

/** Enlace de YouTube ya validado: solo el id de 11 caracteres; las URL se construyen siempre con hosts fijos. */
public record YouTubeLink(String videoId) {

    private static final Pattern ID = Pattern.compile("^[A-Za-z0-9_-]{11}$");

    public YouTubeLink {
        if (videoId == null || !ID.matcher(videoId).matches()) throw new IllegalArgumentException("id de YouTube no válido");
    }

    public String watchUrl() { return "https://www.youtube.com/watch?v=" + videoId; }

    /** Modo de privacidad mejorada (sin cookies hasta reproducir). */
    public String embedUrl() { return "https://www.youtube-nocookie.com/embed/" + videoId; }

    public String thumbnailUrl() { return "https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg"; }
}
